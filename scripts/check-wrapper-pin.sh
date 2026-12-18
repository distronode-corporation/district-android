#!/usr/bin/env sh

# SPDX-FileCopyrightText: Distronode Corporation
#
# SPDX-License-Identifier: Apache-2.0

#
# Check gradle/wrapper/gradle-wrapper.jar.sha256 against the checksum Gradle publishes for that
# version, BEFORE anything runs the wrapper jar.
#
# gradlew runs the jar only if it has the pinned SHA-256, so the pin decides what runs. This
# proves the pin is a jar Gradle released, independent of whoever last edited it, and it does so
# without running anything: it reads the pin and downloads Gradle's published checksum file.
# CI runs it before the first ./gradlew; gradle/actions/wrapper-validation checks the installed
# jar again afterwards. CONTRIBUTING.md, "Upgrading the Gradle wrapper".
#
# POSIX shell; needs curl or wget.
#
# Usage:  scripts/check-wrapper-pin.sh
set -u

root=$( cd "$( dirname "$0" )/.." > /dev/null && pwd ) || exit 1
pin_file=$root/gradle/wrapper/gradle-wrapper.jar.sha256

fail () {
    echo "check-wrapper-pin: $*" >&2
    exit 1
}

[ -f "$pin_file" ] || fail "$pin_file is missing."
pinned_line=$( grep -v '^#' "$pin_file" | tr -d '\r' | sed -n '/./{p;q;}' )
pinned_sha256=${pinned_line%% *}
pinned_name=${pinned_line##* }
case $pinned_name in
  gradle-*-wrapper.jar) : ;;
  *) fail "$pin_file does not name a gradle-<version>-wrapper.jar." ;;
esac
case $pinned_sha256 in
  *[!0-9a-f]* | '') fail "$pin_file does not hold a SHA-256." ;;
esac
[ "${#pinned_sha256}" -eq 64 ] || fail "$pin_file does not hold a SHA-256."

url=https://services.gradle.org/distributions/$pinned_name.sha256
if command -v curl > /dev/null 2>&1 ; then
    published=$( curl -fsSL --retry 3 --connect-timeout 30 --speed-limit 1 --speed-time 60 "$url" )
elif command -v wget > /dev/null 2>&1 ; then
    published=$( wget -q --tries=3 --timeout=60 -O - "$url" )
else
    fail "neither curl nor wget is available to download $url."
fi || fail "could not download $url."
published=$( printf '%s' "$published" | tr -d ' \r\n' )

[ "$published" = "$pinned_sha256" ] ||
    fail "$pin_file pins $pinned_sha256, but Gradle publishes $published for $pinned_name ($url)."
echo "check-wrapper-pin: $pinned_name pin $pinned_sha256 matches Gradle's published checksum."
