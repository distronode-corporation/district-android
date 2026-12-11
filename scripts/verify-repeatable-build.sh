#!/usr/bin/env sh

# SPDX-FileCopyrightText: Distronode Corporation
#
# SPDX-License-Identifier: Apache-2.0

#
# Build the UNSIGNED release APK twice from clean and check that the two are identical.
#
# What this proves: the same commit, on the same machine and toolchain, gives the same bytes,
# apart from the one documented difference below. It does not prove that a different machine gives
# the same bytes; that is the next step.
#
# Both builds run with no signing variables, so the APK carries no signature block: no v1
# META-INF/*.SF or MANIFEST.MF digest list and no v2/v3 signing block, so no signature can differ
# because of the allowed entry. No signature has to be stripped first; the script fails if one turns
# up. Each build starts from `clean`, skips the Gradle build cache and reruns every task, so the
# second build cannot reuse the first build's outputs.
#
# On a difference it prints `diffoscope` output when diffoscope is installed (CI installs it),
# and saves both APKs under build/repeatable/ either way.
#
# ONE ALLOWED DIFFERENCE (decided by the maintainer, #213). Exactly one APK entry may differ:
#
#   assets/sentry-debug-meta.properties, and within it only the `io.sentry.ProguardUuids=` line.
#
# Why: the Sentry Gradle plugin derives that UUID from the R8 mapping file, and R8 (9.6.1) does not
# write the mapping's `ComposeStackTrace -> $$compose:` section the same way twice. The lines come
# out in a different order, and where two inlined lambdas share one Compose group key, which of them
# the key names varies. The dex files do not change (the mapping's `pg_map_id` is the same), but the
# mapping's `pg_map_hash` and so the UUID do. This is an upstream R8 nondeterminism; upstream report
# pending. The mapping is not shipped, so it is checked separately: it may differ only inside that
# section and on its `# pg_map_hash:` line.
#
# How the APKs are compared:
#   1. Whole file with `cmp`. Identical: PASS, and the log says the allowed entry did not differ.
#   2. Otherwise the allowed entry must be in both APKs, have exactly one UUID line, and differ only
#      on that line and in its zip record's CRC and deflated size. Both APKs are copied with that
#      one entry deleted (`zip -d` copies every other entry's bytes as they are), and the copies
#      must be identical with `cmp`.
#   3. The deflated size of that entry depends on the UUID, so when it differs every later entry's
#      offset and the alignment padding in the local headers of later stored entries move with it.
#      Only in that case, and only those, are excluded: `zipinfo -v` of the two copies, with the
#      offsets masked, must be identical (every entry's name, order, method, sizes, CRC, times,
#      attributes and central extra fields), and so must every entry's local header (apart from
#      its extra field, where the padding sits), name and compressed bytes.
#   Anything else fails, and the log says which allowed path, if any, was taken.
#
# `--compare` (two APKs) and `--compare-mappings` (two R8 mappings) run only that comparison,
# without building; scripts/verify-repeatable-build.test.sh uses them.
#
# POSIX shell, no Python, for the reason given in verify-release-minification.sh. Step 1 needs only
# `cmp`; steps 2 and 3 also need `zip`, `unzip` and `zipinfo` (Info-ZIP), and `sha256sum`.
#
# Usage:  scripts/verify-repeatable-build.sh
#         scripts/verify-repeatable-build.sh --compare <apk-1> <apk-2> <work dir>
#         scripts/verify-repeatable-build.sh --compare-mappings <mapping-1> <mapping-2> <work dir>
set -u

ALLOWED_ENTRY=assets/sentry-debug-meta.properties
ALLOWED_LINE='^io\.sentry\.ProguardUuids='

# The deflated size of one zip entry, from its central directory record.
compressed_size() {
  zipinfo -v "$1" "$2" | sed -n 's/^  compressed size: *\([0-9]*\) bytes$/\1/p'
}

# `zipinfo -v` with the fields that only record WHERE things sit masked: the archive size, the
# central directory's offset, every local header offset, and the "extra bytes preceding this file"
# note, which is how zipinfo shows alignment padding in a local header. Blank lines go too, since
# that note brings one. Everything else stays.
# With a second argument, only that entry.
zipinfo_without_offsets() {
  zipinfo -v "$@" | sed -E \
    -e '/^Archive:/d' \
    -e '/^ *$/d' \
    -e '/Zip archive file size:|end-cent-dir record offset:|offset of local header from start of archive:/d' \
    -e '/^  There are an extra [0-9]+ bytes preceding this file\.$/d' \
    -e '/^ +\([0-9A-F]+h\) bytes$/d' \
    -e '/^  is [0-9]+ \([0-9A-F]+h\)\.$/d'
}

# An unsigned 16-bit little-endian number at a byte offset of a file. Fails when the two bytes
# are not there (od prints fewer than two), so a caller's `|| return 1` holds.
le16() {
  od -An -tu1 -j "$2" -N2 "$1" | awk 'NF == 2 { print $1 + 256 * $2; ok = 1 } END { exit !ok }'
}

# One line per entry, numbered as `zipinfo -v` numbers them: the SHA-256 of the entry's local
# header without its extra field length (bytes 0 to 27), its name, and its compressed bytes. What
# it leaves out is exactly what alignment moves: the extra field, where the padding sits, and the
# offsets. Fails when sha256sum fails: it is the last command of its pipeline, so its exit status
# is the pipeline's (POSIX sh has no pipefail). The caller refuses an empty or malformed hash.
raw_entries() {
  zipinfo -v "$1" | sed -n \
    -e 's/^  offset of local header from start of archive: *\([0-9]*\)$/o \1/p' \
    -e 's/^  compressed size: *\([0-9]*\) bytes$/c \1/p' | {
    n=0
    while read -r kind value; do
      if [ "$kind" = o ]; then
        n=$((n + 1))
        off=$value
        continue
      fi
      name_len=$(le16 "$1" $((off + 26))) || return 1
      extra_len=$(le16 "$1" $((off + 28))) || return 1
      hash=$({
        tail -c +$((off + 1)) "$1" | head -c 28
        tail -c +$((off + 31)) "$1" | head -c "$name_len"
        tail -c +$((off + 31 + name_len + extra_len)) "$1" | head -c "$value"
      } | sha256sum) || return 1
      echo "${hash%% *} central directory entry #$n"
    done
  }
}

# Compare two unsigned APKs, allowing only the difference documented at the top of this file.
# Returns 0 on a pass, 1 on a failure; each outcome prints one line saying what was found. The
# working copies are deleted either way, so a failed job's artifact holds the two APKs once.
compare_apks() {
  compare_apks_keeping_copies "$@"
  result=$?
  rm -f "$3/stripped-1.apk" "$3/stripped-2.apk"
  return "$result"
}

compare_apks_keeping_copies() {
  a=$1
  b=$2
  work=$3
  if cmp -s "$a" "$b"; then
    echo "PASS: the two unsigned release APKs are byte for byte identical"
    echo "allowed entry $ALLOWED_ENTRY: did not differ"
    return 0
  fi
  for tool in zip unzip zipinfo sha256sum; do
    if ! command -v "$tool" >/dev/null 2>&1; then
      echo "FAIL: the APKs differ, and $tool (needed to compare them entry by entry) is not installed"
      return 1
    fi
  done
  for apk in "$a" "$b"; do
    if ! unzip -Z1 "$apk" | grep -qxF "$ALLOWED_ENTRY"; then
      echo "FAIL: the APKs differ, and $apk has no $ALLOWED_ENTRY, so the difference is not the allowed one"
      return 1
    fi
  done
  if ! unzip -p "$a" "$ALLOWED_ENTRY" >"$work/allowed-1" ||
     ! unzip -p "$b" "$ALLOWED_ENTRY" >"$work/allowed-2"; then
    echo "FAIL: could not read $ALLOWED_ENTRY from the APKs into $work"
    return 1
  fi
  if cmp -s "$work/allowed-1" "$work/allowed-2"; then
    echo "FAIL: the APKs differ, but not in $ALLOWED_ENTRY, whose content is identical in both"
    return 1
  fi
  for n in 1 2; do
    if [ "$(grep -c -e "$ALLOWED_LINE" "$work/allowed-$n")" -ne 1 ]; then
      echo "FAIL: $ALLOWED_ENTRY in build $n does not have exactly one io.sentry.ProguardUuids line"
      return 1
    fi
  done
  grep -v -e "$ALLOWED_LINE" "$work/allowed-1" >"$work/allowed-1.rest"
  grep -v -e "$ALLOWED_LINE" "$work/allowed-2" >"$work/allowed-2.rest"
  if ! cmp -s "$work/allowed-1.rest" "$work/allowed-2.rest"; then
    echo "FAIL: $ALLOWED_ENTRY differs in more than its io.sentry.ProguardUuids line:"
    diff "$work/allowed-1" "$work/allowed-2" | head -20
    return 1
  fi
  # The entry's own record may differ only where its content does: CRC and deflated size.
  zipinfo_without_offsets "$a" "$ALLOWED_ENTRY" | grep -v -e 'CRC value' -e '^  compressed size:' >"$work/allowed-1.zipinfo"
  zipinfo_without_offsets "$b" "$ALLOWED_ENTRY" | grep -v -e 'CRC value' -e '^  compressed size:' >"$work/allowed-2.zipinfo"
  if ! cmp -s "$work/allowed-1.zipinfo" "$work/allowed-2.zipinfo"; then
    echo "FAIL: the zip record of $ALLOWED_ENTRY differs in more than its CRC and deflated size:"
    diff "$work/allowed-1.zipinfo" "$work/allowed-2.zipinfo" | head -20
    return 1
  fi

  cp "$a" "$work/stripped-1.apk"
  cp "$b" "$work/stripped-2.apk"
  if ! zip -q -nw -d "$work/stripped-1.apk" "$ALLOWED_ENTRY" ||
     ! zip -q -nw -d "$work/stripped-2.apk" "$ALLOWED_ENTRY"; then
    echo "FAIL: could not delete $ALLOWED_ENTRY from a copy of the APKs"
    return 1
  fi
  if cmp -s "$work/stripped-1.apk" "$work/stripped-2.apk"; then
    how="the rest of the two APKs is byte for byte identical"
  else
    size1=$(compressed_size "$a" "$ALLOWED_ENTRY")
    size2=$(compressed_size "$b" "$ALLOWED_ENTRY")
    if [ "$size1" = "$size2" ]; then
      echo "FAIL: the APKs differ outside $ALLOWED_ENTRY (byte comparison with that entry deleted)"
      return 1
    fi
    zipinfo_without_offsets "$work/stripped-1.apk" >"$work/zipinfo-1.txt"
    zipinfo_without_offsets "$work/stripped-2.apk" >"$work/zipinfo-2.txt"
    if ! cmp -s "$work/zipinfo-1.txt" "$work/zipinfo-2.txt"; then
      echo "FAIL: the APKs' entries differ outside $ALLOWED_ENTRY (zipinfo, offsets masked):"
      diff "$work/zipinfo-1.txt" "$work/zipinfo-2.txt" | head -40
      return 1
    fi
    if grep -q 'extended local header: *yes' "$work/zipinfo-1.txt"; then
      echo "FAIL: an entry has a data descriptor, which the entry by entry comparison does not cover"
      return 1
    fi
    if ! raw_entries "$work/stripped-1.apk" >"$work/raw-1.sha256" ||
       ! raw_entries "$work/stripped-2.apk" >"$work/raw-2.sha256"; then
      echo "FAIL: could not read or hash the APKs' local headers and compressed bytes"
      return 1
    fi
    # Never a match on nothing: each list must be non-empty and every line a well-formed hash.
    for n in 1 2; do
      if [ ! -s "$work/raw-$n.sha256" ] ||
         grep -qvE '^[0-9a-f]{64} central directory entry #[0-9]+$' "$work/raw-$n.sha256"; then
        echo "FAIL: the entry hashes of build $n are empty or malformed, so the APKs' entries cannot be compared"
        return 1
      fi
    done
    if ! cmp -s "$work/raw-1.sha256" "$work/raw-2.sha256"; then
      echo "FAIL: the APKs' entries differ outside $ALLOWED_ENTRY (local header or compressed bytes):"
      diff "$work/raw-1.sha256" "$work/raw-2.sha256" | head -20
      return 1
    fi
    how="its deflated size differs ($size1 vs $size2 bytes), which moves later entries' offsets and alignment padding; every other entry's central record, local header and compressed bytes are identical"
  fi
  echo "PASS: the two unsigned release APKs are identical apart from the allowed entry"
  echo "allowed entry $ALLOWED_ENTRY: DIFFERED, only in its UUID line ($how):"
  grep -e "$ALLOWED_LINE" "$work/allowed-1" | sed 's/^/  build 1: /'
  grep -e "$ALLOWED_LINE" "$work/allowed-2" | sed 's/^/  build 2: /'
  return 0
}

# The R8 mapping is not in the APK, but the Sentry UUID comes from it, so it is checked too. It may
# differ only inside the `ComposeStackTrace -> $$compose:` section and on its `# pg_map_hash:` line.
mapping_outside_allowed() {
  awk '
    /^ComposeStackTrace -> \$\$compose:$/ { skip = 1; next }
    skip && /^[^ #]/ { skip = 0 }
    skip { next }
    /^# pg_map_hash: / { next }
    { print }
  ' "$1"
}

compare_mappings() {
  m1=$1
  m2=$2
  work=$3
  if [ ! -s "$m1" ] && [ ! -s "$m2" ]; then
    echo "R8 mapping: neither build wrote one, so not compared"
    return 0
  fi
  if [ ! -s "$m1" ] || [ ! -s "$m2" ]; then
    echo "FAIL: only one of the two builds wrote an R8 mapping"
    return 1
  fi
  if cmp -s "$m1" "$m2"; then
    echo "R8 mapping: identical"
    return 0
  fi
  mapping_outside_allowed "$m1" >"$work/mapping-1.outside"
  mapping_outside_allowed "$m2" >"$work/mapping-2.outside"
  if cmp -s "$work/mapping-1.outside" "$work/mapping-2.outside"; then
    rm -f "$work/mapping-1.outside" "$work/mapping-2.outside"
    echo "R8 mapping: DIFFERED, only in its ComposeStackTrace section and pg_map_hash line (allowed, upstream R8 nondeterminism)"
    return 0
  fi
  echo "FAIL: the R8 mappings differ outside the ComposeStackTrace section and the pg_map_hash line:"
  diff "$work/mapping-1.outside" "$work/mapping-2.outside" | head -40
  return 1
}

case "${1:-}" in
  --compare)
    [ $# -eq 4 ] || { echo "usage: $0 --compare <apk-1> <apk-2> <work dir>"; exit 2; }
    compare_apks "$2" "$3" "$4"
    exit $? ;;
  --compare-mappings)
    [ $# -eq 4 ] || { echo "usage: $0 --compare-mappings <mapping-1> <mapping-2> <work dir>"; exit 2; }
    compare_mappings "$2" "$3" "$4"
    exit $? ;;
esac

cd "$(dirname "$0")/.." || exit 1

: "${JAVA_HOME:=/usr/lib/jvm/java-21-openjdk-amd64}"
: "${ANDROID_HOME:=$HOME/Android/Sdk}"
export JAVA_HOME ANDROID_HOME

OUT=build/repeatable
rm -rf "$OUT"
mkdir -p "$OUT"

build() {
  n=$1
  echo "== build $n: clean, unsigned :app:assembleRelease =="
  if ! ./gradlew --no-daemon --no-build-cache --no-configuration-cache --rerun-tasks \
      clean :app:assembleRelease -q >"$OUT/build-$n.log" 2>&1; then
    echo "build $n FAILED, see $OUT/build-$n.log"
    tail -20 "$OUT/build-$n.log"
    exit 1
  fi
  apk=$(find app/build/outputs/apk/release -name '*-unsigned.apk' 2>/dev/null | head -1)
  if [ -z "$apk" ]; then
    echo "build $n produced no unsigned release APK (is a signing variable set?)"
    ls -R app/build/outputs/apk/release 2>/dev/null
    exit 1
  fi
  cp "$apk" "$OUT/app-release-$n.apk"
  # A v2/v3 signature block sits before the zip central directory and is tagged with this magic.
  if grep -q 'APK Sig Block 42' "$OUT/app-release-$n.apk"; then
    echo "build $n is signed; this check needs an unsigned build"
    exit 1
  fi
  sha256sum "$OUT/app-release-$n.apk"
  # R8's mapping names the original class and member behind any differing dex entry. The hashes
  # cover the project's own compiled release classes only, not the dependency JARs R8 also reads.
  cp app/build/outputs/mapping/release/mapping.txt "$OUT/mapping-$n.txt" 2>/dev/null || true
  find . -path ./build -prune -o -path '*/build/*' -name '*.class' -path '*elease*' -type f -print \
    | LC_ALL=C sort | xargs sha256sum >"$OUT/classes-$n.sha256" 2>/dev/null || true
}

build 1
build 2

status=0
compare_apks "$OUT/app-release-1.apk" "$OUT/app-release-2.apk" "$OUT" || status=1
compare_mappings "$OUT/mapping-1.txt" "$OUT/mapping-2.txt" "$OUT" || status=1
[ "$status" -eq 0 ] && exit 0

echo "FAIL: the two unsigned release APKs or R8 mappings differ beyond the allowed difference"
if command -v diffoscope >/dev/null 2>&1; then
  diffoscope --text "$OUT/diffoscope.txt" "$OUT/app-release-1.apk" "$OUT/app-release-2.apk"
  head -200 "$OUT/diffoscope.txt"
else
  echo "diffoscope is not installed; first differing bytes:"
  cmp "$OUT/app-release-1.apk" "$OUT/app-release-2.apk" | head -5
fi
if [ -s "$OUT/classes-1.sha256" ]; then
  echo "== project compiled release classes whose hashes differ between the builds (nothing below: they match) =="
  diff "$OUT/classes-1.sha256" "$OUT/classes-2.sha256" | head -40
fi
if [ -s "$OUT/mapping-1.txt" ]; then
  echo "== R8 mapping lines that differ =="
  diff "$OUT/mapping-1.txt" "$OUT/mapping-2.txt" | head -40
fi
exit 1
