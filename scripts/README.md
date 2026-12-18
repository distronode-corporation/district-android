# district-android verification scripts

Checks that the ordinary Gradle gate cannot make.

⛔ **These live in the repo because they find real defects.** A throwaway script has to be re-derived
from scratch for each new screen and the reasoning it encodes is never reviewable. Everything here is
reusable when the app gains a new screen.

## `check-wrapper-pin.sh`

Checks the Gradle wrapper pin (`gradle/wrapper/gradle-wrapper.jar.sha256`) against the checksum
Gradle publishes for that version, without running anything. `gradlew` runs the wrapper jar only if
it has the pinned SHA-256, so this proves the pin is a jar Gradle released before anything runs it.
CI runs it before the first `./gradlew` in every job that runs one: `ci.yml` (`verify`, `french`,
`repeatable`), `codeql.yml` (the manual build), `release.yml` and `dependency-submission.yml`. Needs
`curl` or `wget`.

## `verify-release-minification.sh`

Builds the R8'd release artifact and asserts every **referenced** `@Serializable` model kept its
serializer. It also checks that the Geist licence text survived resource shrinking, because the
font's licence requires it to ship with the font files.

⛔ **`assembleDebug` proves nothing about this.** Debug builds do not minify, so a missing keep rule is
invisible locally and surfaces as a decode failure in a Play track. R8 can be enabled with
kotlinx.serialization in use and nothing will say so until `assembleRelease` is actually run.

⚠️ Two traps this script had to learn:

- **Read `mapping.txt`, not the dex.** R8 renames everything, so searching the dex for original class
  names reports zero matches even when all the serializers are present. The mapping file's left-hand
  column is the authoritative list of what survived.
- **A stripped serializer is only a bug if the DTO is reachable.** R8 removes unreachable code by
  design, so a DTO whose screen is not built yet is *correctly* absent. Failing on those would train
  everyone to ignore the script, so they are reported as notes. This is how the missing
  create-contact form was found: `CreateContactRequest` was referenced in source but reachable from
  nothing.

Static only. A full decode under R8 needs a signed-in device, and the login leg needs a browser the
emulator does not have.

## `verify-repeatable-build.sh`

Builds the unsigned release APK (`:app:assembleRelease` with no signing variables) twice, each time
from `clean` with the Gradle build cache off and every task rerun, and checks that the two APKs are
byte for byte identical apart from one documented difference (below). CI's `repeatable` job runs it
on every pull request and every push to `main`, after `verify-repeatable-build.test.sh`, which tests
the comparison itself against small zips and mappings.

What a pass shows: two clean builds of the same commit, on one machine and toolchain, gave
identical bytes, apart from that one difference. It says nothing about a later build, or one on
another machine.

### The one allowed difference

Exactly one APK entry may differ, and only in one line: `assets/sentry-debug-meta.properties`, its
`io.sentry.ProguardUuids=` line. Alongside it, the R8 mapping (not shipped, but compared) may differ
only inside its `ComposeStackTrace -> $$compose:` section and on its `# pg_map_hash:` line.

Why: R8 (9.6.1) does not write the mapping's `ComposeStackTrace` section the same way in two clean
builds of the same input. Its lines come out in a different order, and where two inlined lambdas
share one Compose group key, which of them the key names varies. The dex files are unaffected (the
mapping's `pg_map_id` is the same), but the mapping's `pg_map_hash` changes, and the Sentry Gradle
plugin derives the debug-meta UUID from the mapping, so that one line of that one asset changes with
it. This is an upstream R8 nondeterminism; upstream report pending. When R8 writes the section
deterministically, remove the allowance (`ALLOWED_ENTRY` and `compare_mappings` in the script).

How it is compared: if the two APKs are identical with `cmp`, the run passes and logs
`allowed entry ...: did not differ`. Otherwise the allowed entry must be in both APKs, have exactly
one UUID line, and differ only on that line (and, in its zip record, only in CRC and deflated size);
both APKs are copied with that one entry deleted (`zip -d`, which copies every other
entry's bytes unchanged), and the copies must be identical with `cmp`. Only when the entry's deflated
size also differs, which moves the offsets and the alignment padding of later entries, does the check
fall back to entry by entry: `zipinfo -v` with those offsets masked (names, order, methods, sizes,
CRCs, times, attributes) must match, and so must every entry's local header (apart from its extra
field, where the padding sits), name and compressed bytes. A pass on either path logs
`allowed entry ...: DIFFERED, only in its UUID line` with both UUIDs. The APKs are unsigned, so there
is no v1 digest list (`META-INF/*.SF`, `MANIFEST.MF`) and no v2/v3 signing block that could differ
because of that entry. These two steps need Info-ZIP's `zip`, `unzip` and `zipinfo`, and `sha256sum`.

```bash
scripts/verify-repeatable-build.sh
```

It needs a JDK 21 and the Android SDK; `JAVA_HOME` defaults to `/usr/lib/jvm/java-21-openjdk-amd64`
and `ANDROID_HOME` to `$HOME/Android/Sdk`. Everything it writes goes under `build/repeatable/`: each
build's log (`build-1.log`, `build-2.log`), the two APKs (`app-release-1.apk`, `app-release-2.apk`),
whose SHA-256 it prints, each build's R8 mapping (`mapping-1.txt`, `mapping-2.txt`) and the SHA-256 of
every compiled release class of the project's own modules (`classes-1.sha256`, `classes-2.sha256`).

A failure is one of:

- **`build <n> FAILED`**: Gradle failed; the last lines of that build's log follow.
- **no unsigned release APK, or `build <n> is signed`**: a signing variable is set in the
  environment. The check needs an unsigned build so the two files can be compared whole.
- **`FAIL: the two unsigned release APKs or R8 mappings differ beyond the allowed difference`**,
  after a line naming what differed: the build is not repeatable. With `diffoscope`
  installed (CI installs it) the script writes `build/repeatable/diffoscope.txt` and prints its
  first 200 lines; without it, the first differing bytes. It then prints the project class hashes
  that differ (none: the project's compiled classes were the same in both builds) and the mapping
  lines that differ, which name the original member behind a differing dex entry. In CI the job uploads
  `build/repeatable/` as the `repeatable-build` artifact. A member R8 does not always optimise the
  same way is pinned in `app/proguard-rules.pro` (#199: the signatures of `emitAbort` and of its
  synthetic accessor, `access$emitAbort$FlowKt__LimitKt`). R8 itself is pinned above the version
  AGP bundles (`settings.gradle.kts`), because the R8 that AGP 9.5.0 embeds did not always type that
  member the same way; the mapping's `# compiler_version:` line shows which R8 ran.

Nothing else is allowlisted. Another accepted difference would need the maintainer's decision,
an entry in the script with its reason, and a test in `verify-repeatable-build.test.sh`.

## `l10n-contracts.py`

Generates `l10n/api_errors.toml` and `l10n/wire_labels.toml`, with their Kotlin lookup tables under
`app/src/main/kotlin/.../l10n/`, from the website's contract files in `contracts/i18n/`. Run it after
those files change, then `tools/l10n/l10n.py gen` for each catalog (CONTRIBUTING.md, "Strings").
`--check` is what CI runs.

`python3 scripts/l10n-contracts.py --sync <monorepo checkout> [--ref <ref>]` does the whole re-sync: it
copies the three contract files byte for byte from `distronode-website/contracts/i18n/` at the ref
(default `origin/main`; fetch first) with `git show`, regenerates, and runs `gen` for both catalogs.

⛔ **The website's French wins.** Wherever the contract has a `fr`, an entry whose committed French differs
takes the contract's, as a draft for the release's sign-off. Until 3.3.0 an unchanged English kept the
committed French, and French-only fixes on the website never reached the app. Android keeps its own French
only where the contract has none (French written by `tools/l10n/l10n.py import`, kept while the English is
unchanged) and in `FR_OVERRIDES`, which holds only while the website's French is still exactly the one it
replaced (today: `live_changed` keeps « paramètres », frcheck's OS word, for the website's « réglages »).
An entry whose French and English are unchanged keeps its `state` and other translation fields. Tests:
`python3 -m unittest discover -s scripts -p 'test_*.py'` (CI runs them).

⚠️ A wire label's English is what this app has always shown (the raw value, or upper-cased for a
region), not the portal's label: W1 changes no English. The portal's English is in each entry's note.

## `french-guard.sh`

`absent` fails when any of the app's own strings, plurals or arrays has a value in any French
configuration (`fr`, `fr-rCA`, `fr-rFR`, `b+fr+CA`), or the per-app language list
(`xml/_generated_res_locale_config`) names French. `present` fails unless every translatable app key
has an `fr-rCA` value, no app key has another French one, and the list names `fr-CA`. release.yml
picks the mode from `DISTRICT_FRENCH` (`true` since 3.0), the variable `release-build.sh` also
passes to Gradle as `-Pdistrict.l10n.fr=<value>`; the French CI job runs `present` on its debug APK.

⛔ **The app's own keys, not "any French configuration".** AndroidX ships French strings in every
build, so the configuration is always there. The app's keys are the ones the catalogs generate into
`app/src/main/res/values` (the l10n.py `@generated` header). A key that resource shrinking removed
from the table is skipped; `string/app_name` must be there.

## `smoke-emulator.sh`

Boots an emulator headless, installs the debug APK, runs the Maestro flow in `.maestro/smoke.yaml`,
and collects the JUnit report and screenshots under `build/smoke/`. Local only; CI does not run it.

```bash
scripts/smoke-emulator.sh --build --avd <your AVD>        # launch leg only
DISTRICT_SMOKE_EMAIL=... DISTRICT_SMOKE_PASSWORD=... \
  scripts/smoke-emulator.sh --build --avd <your AVD>      # the full authenticated tour
```

⛔ **It checks the APK's package against the flow's `appId` before booting anything** (when `aapt2` is in
the SDK's build tools; without it the check is skipped with a warning). The debug build
installs as `com.distronode.districtai.debug`; a flow naming another id launches nothing and fails as a
missing element, which reads like a broken screen.

⚠️ Without both credentials the flow runs its launch leg only and still passes, and the script says
which of the two it ran. A green run without credentials proves the app starts, not that the
authenticated screens work.

## `verify-{overview,calls,contacts}-against-db.sh`

Drive the real route handlers against a real PostgreSQL, with a real bearer token, and compare the
responses against the committed contract fixtures: keys and types, every row.

⛔ **The committed fixtures are generated with the data layer MOCKED, which cannot catch a column whose
real values differ in shape from the seed data.** That is the entire reason these exist. The kinds of
defect they catch:

| Defect | Why the mocked fixtures miss it |
|---|---|
| `analysis` is a JSON **object**, not a string | Every seed row had it `null`, so the fixture never exercised the field. The DTO was `String?` and would have thrown on any real call carrying an analysis blob. |
| `subscriptionTier` is **not lowercase** (`VoicePro`) | A doc can claim lowercase. `== "voicepro"` would silently never match. |
| Offset paging **repeats a row** when one is inserted mid-scroll | Reproduced by fetching page 1, inserting a call, fetching page 2. A duplicate key crashes a `LazyColumn`, so this is a crash on the most ordinary event on that screen. |
| A missing `createdAt` tie-break **loses rows** | Without `id desc` in the contacts ordering, **2 of 40** rows become unreachable and 2 duplicate. Bulk imports write hundreds of rows sharing one timestamp. |

Run one after regenerating any fixture, and write a new one for each new screen. They need a
local copy of the District AI server with a test database, and the server is not public, so these
three are maintainer tools; of the verification scripts, CI runs only
`verify-release-minification.sh`, `verify-repeatable-build.sh` and its test,
`verify-repeatable-build.test.sh`.

### What each one checks

- **`verify-overview-against-db.sh`** calls `GET /api/district/workspace/list`, takes the first
  workspace it returns, and calls `GET /api/district/overview` for it. It compares both responses
  with `contracts/district-workspace-list.json` and `contracts/district-overview.json`, keys and
  value types, nested objects included, and every row of `recentCalls`, not only the first. It also
  prints the real `subscriptionTier`, `role` and `region` values, fails on a `role` outside
  `agency`, `client` and `viewer`, and notes a `subscriptionTier` that is not lowercase. It seeds
  nothing, so it needs no `DISTRICT_PSQL`; `DISTRICT_WS` is used only to warm the overview route.
- **`verify-calls-against-db.sh`** seeds calls and checks the calls feed against its fixtures,
  including the paging case in the table above (a call inserted between two pages).
- **`verify-contacts-against-db.sh`** seeds 40 contacts that share one `createdAt` (as a bulk import
  writes them) and walks every page of `GET /api/district/contacts`, 10 at a time. Its headline
  check is the `id desc` tie-break: no row on two pages, all 40 reachable, and a stable order. It
  also checks the `limit` clamp (100000 becomes 100, `abc` the default 10), that a negative
  `offset` becomes 0, that an unknown `contactId` is a 404, that phone-less contacts and a null
  `dgiStatus` decode, the shapes of the JSON columns (`socialHandles` an object, `visualMemory` an
  array), every row's keys and types against `contracts/district-contacts.json`, and that
  `GET /api/district/contacts/get` returns exactly the row the list did, in the envelope of
  `contracts/district-contact-detail.json`.

### Reading the output

Each check prints one line: `PASS`, `FAIL` (counted), or `NOTE` (worth a look, not a failure: for
example a fixture key that the real response does not carry, or a value whose case differs from
what a document claims). A run ends with `ALL CHECKS PASSED`, or with `FAILURES:` and the counts,
and exits non-zero when anything failed. A `FAIL` that names unmodelled keys is the dangerous
direction: the real response carries a field the fixture, and so the app's model, does not.

The warm-up, the PKCE sign-in and the PASS/FAIL/NOTE helpers live once, in `lib/district-auth.sh`,
which all three source. A change to the native sign-in flow is one edit there.

### What they need

- **A local copy of the District AI server** from its (private) repository, run in development mode
  with its local mock session turned on, so that a sign-in resolves to a real user in the test
  database. Its Redis must be running too. The scripts reach it at `http://127.0.0.1:3100`; set
  `DISTRICT_BASE_URL` to use another address.
- **Its test database, reachable with `psql`.** The calls and contacts scripts seed rows with it.
  The default command is the maintainers' own local container; set `DISTRICT_PSQL` to any `psql`
  invocation that reaches the database, with `-qtAX` so the output is bare values.
- **`DISTRICT_WS`**: the id of a workspace in that database.

```bash
DISTRICT_WS=<workspace id> DISTRICT_PSQL='psql -h 127.0.0.1 -U postgres -d <database> -qtAX' \
  scripts/verify-calls-against-db.sh
```

The mock session is off in production by construction. The native sign-in route resolves the user
from the database by email, so a mock session maps to a real user and the full PKCE exchange works
locally.

⚠️ **Every script warms the routes first, and that is not optional.** The server in development mode
compiles a route on its first hit (several seconds for the native sign-in route) while the
authorization code's TTL is 120s, so an unwarmed run spends the budget on compilation and fails
with an opaque `refused (unknown)` that reads like a PKCE bug.

⚠️ **Capture the token-exchange response before parsing it.** Piping `curl` straight into a JSON
extractor turns any failure into a bare "no access token" with no clue why.

⚠️ Seeded rows use a fixed `id` prefix and are removed by an `EXIT` trap, so an interrupted run
still cleans up.

## `coverage-figures.py`

Prints the measured aggregate line and branch coverage, covered of total and as a percentage, from
Kover's `unit` report (`build/reports/kover/reportUnit.xml`, written by `./gradlew
:koverXmlReportUnit`). CI runs it right after `:koverVerifyUnit`, which holds the floors in
`build.gradle.kts` but prints neither figure. It reads only the report-level counters, and fails
rather than print a figure it cannot read.

## Release scripts

`release.yml` and `submit.yml` call these four; none of them is meant to be run by hand against the
real store. Credentials and tokens come only from the workflow's environment, never from arguments.

- **`release-version.sh`** prints the `version_code` and `version_name` a release build of the
  checkout carries, in the shape `$GITHUB_OUTPUT` takes. The versionCode is `BUILD_NUMBER_OFFSET`
  (default 4101) plus the commit count of `HEAD`, the same arithmetic as `app/build.gradle.kts`.
  It refuses a shallow clone, and with `--tag <tag>` also refuses a tag whose version differs
  from versionName, a `HEAD` that is not the tagged commit, or a tagged commit that is not on
  `main`.
- **`release-notes.sh <version>`** prints the Google Play release notes for one version: en-US from
  that version's `CHANGELOG.md` section, flattened to plain text, and any other language from
  `release-notes/<language>/<version>.txt`. `--dir <out>` writes every language as
  `<out>/<language>.txt`. It fails, rather than truncating or falling back to English, when a
  section or file is missing, empty, or over Play's 500 characters.
- **`play-publish.sh`** makes the Google Play Developer API calls: `upload` sends the bundle and its
  R8 mapping to the internal track, `submit` releases an uploaded bundle to production with
  per-language notes (each listing language needs its own file), and `status` prints every track
  that holds a versionCode. It is safe to re-run: a bundle Play already holds is not uploaded
  again, and a build already in production is never sent for review twice.
- **`github-release.sh`** builds and publishes the GitHub Release for a tag that has just been
  submitted for review. `print` writes the body to stdout and touches nothing, `publish` creates
  the release, marked Latest, in one call and never as a draft (releases here are immutable), and
  `build-run` prints the id of the release.yml run that built the tag. A release that already
  exists is left as it is.

Their tests are in `scripts/release-scripts.test.sh`, which CI runs on every pull request. They
also cover `gsm-secret.sh`, `release-build.sh` and `french-guard.sh`, and need no network: `curl`,
`gh`, Gradle, `keytool` and `aapt2` are stubs that answer from fixtures and record every call. Run
them locally with:

```bash
scripts/release-scripts.test.sh
```
