# Contributing to District AI for Android

Questions, ideas and "how do I…" go to
[GitHub Discussions](https://github.com/distronode-corporation/district-android/discussions).
Issues are for reproducible bugs in this app's code, and security reports go through
[SECURITY.md](SECURITY.md).

New here? Issues labelled [good first issue](https://github.com/distronode-corporation/district-android/issues?q=is%3Aissue%20is%3Aopen%20label%3A%22good%20first%20issue%22) are small, well scoped and need no access beyond this repository.

## Layout

```
app/                     The application module: Compose screens under ui/, navigation,
                         the Telecom softphone and incoming calls, push, app links,
                         sign-in, and AppContainer, which wires everything together.
core/core-model/         API types (kotlinx.serialization) and the contract fixture tests.
core/core-network/       The HTTP client, the API interfaces, error-envelope mapping, and
                         EndpointParityTest.
core/core-auth/          Keystore-backed token storage and the refresh coordinator.
core/core-data/          Repositories and the active-workspace state.
core/core-designsystem/  Design tokens and primitive composables. No project dependencies.
core/core-media/         LiveKit behind the CallEngine interface.
build-logic/             Convention plugins (district.android.*).
contracts/               Server-generated API fixtures. Never edited by hand.
l10n/                    android.toml, the catalog every user-visible string comes from, and
                         scheduling.toml, the native scheduling admin's own catalog.
tools/l10n/              The catalog tools, vendored from the maintainers' monorepo.
i18n/fr-CA/              signoff.json, the release's French sign-off, which
                         scripts/check-fr-signoff.py holds the catalogs to on a tag.
parity/                  Snapshot of the iOS client's endpoint list.
release-notes/           Google Play release notes for languages other than en-US,
                         <language>/<version>.txt (en-US is the CHANGELOG section).
scripts/                 verify-release-minification.sh (CI), the release scripts that
                         release.yml and submit.yml run (tested by
                         release-scripts.test.sh), smoke-emulator.sh (the local Maestro
                         lane), and maintainer scripts that need the (private) server
                         running locally.
```

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) has the longer version.

## Setup

JDK 21 and an Android SDK with platform `android-37.1` and build tools `37.0.0`. Set
`ANDROID_HOME`, or put `sdk.dir=/path/to/sdk` in `local.properties` (gitignored). Android
Studio works but is not required; everything below is plain Gradle.

## The inner loop

```sh
./gradlew :core:core-model:testDebugUnitTest                            # one module
./gradlew :app:testDebugUnitTest --tests '*ContactsScreenTest'          # one class
./gradlew detekt -PdetektAutoCorrect                                    # fix formatting
```

Unit tests run on the JVM. UI tests use Robolectric and the Compose test rule, so no device
or emulator is needed for anything CI runs. Tests never talk to the real service: HTTP is
exercised against MockWebServer, and response shapes come from `contracts/`.

## The whole local gate

This is exactly what CI's one job runs:

```sh
python3 tools/l10n/l10n.py vendor --check --dest tools/l10n
python3 scripts/l10n-contracts.py --check
python3 tools/l10n/l10n.py check l10n/android.toml --gen android:l10n/res --opt name=strings
python3 tools/l10n/l10n.py check l10n/numbers.toml --gen android:l10n/res --opt name=numbers
python3 tools/l10n/l10n.py check l10n/api_errors.toml --gen android:l10n/res --opt name=api_errors
python3 tools/l10n/l10n.py check l10n/wire_labels.toml --gen android:l10n/res --opt name=wire_labels
python3 tools/l10n/l10n.py check l10n/scheduling.toml --gen android:l10n/res --opt name=scheduling
python3 tools/l10n/frcheck.py all --termbase '' --tm '' .
python3 scripts/check-fr-signoff.py --self-test
scripts/check-wrapper-pin.sh         # the wrapper pin against Gradle's published checksum
./gradlew detekt lintDebug testDebugUnitTest assembleDebug
# then: at least one test result must exist (CI sums every module's result XMLs)
./gradlew :koverLogUnit :koverVerifyUnit
scripts/verify-release-minification.sh
scripts/release-scripts.test.sh      # the release scripts, against a stub of the Google APIs
```

A few things these gates are strict about, so they do not surprise you in review:

- **Lint runs with `abortOnError` and no baseline.** Fix the finding; if one genuinely cannot
  be fixed, disable that check by name with the reason written beside it in
  `build-logic/convention/src/main/kotlin/district.android.base.gradle.kts`.
- **Coverage floors only go up.** `LINE_COVERAGE_FLOOR` and `BRANCH_COVERAGE_FLOOR` in
  `build.gradle.kts` are set by decision, below the measured values with some headroom, so
  rounding drift does not red the build; the comment above them records the current
  measurement and the headroom. Raise them when coverage rises; do not lower one to make a
  build pass.
- **A new module must be added to the `kover { }` dependency list** in `build.gradle.kts`,
  or it is silently left out of the coverage measurement.
- **Release builds minify.** `assembleDebug` does not run R8, so a missing keep rule only
  shows up in `verify-release-minification.sh`. Add keep rules to `app/proguard-rules.pro`.

## Dependencies

Versions live in `gradle/libs.versions.toml` and every configuration is locked. After
changing a version, regenerate the lockfiles with the command in the "Regenerating the
lockfiles" note in `build.gradle.kts` and commit them in the same change. A raised version
without its lockfiles fails dependency resolution ("enforced by Dependency Locking"), and a
lowered one is silently overridden by the lock, so neither does what the diff says.
Dependabot regenerates every module's lockfile in its own pull requests, so a red one is a
real failure of the upgrade. AGP, Robolectric and the Gradle wrapper arrive one pull request
at a time, outside the weekly group. Kotlin (with the Compose compiler plugin) gets no
Dependabot pull request at all: it follows the version AGP bundles and is bumped by hand in the
same change as AGP. See `.github/dependabot.yml`.

New dependencies are a supply-chain decision. `settings.gradle.kts` restricts where
dependencies may resolve from, and JitPack is admitted for one module only; do not widen that.
Google's Maven Central mirror on Cloud Storage is on that list as a copy of Maven Central, not
a new source: it is asked before `mavenCentral()` because Central throttles CI with 429, and
the comment above it in `settings.gradle.kts` says why it goes first.

### Upgrading the Gradle wrapper

The wrapper jar (`gradle/wrapper/gradle-wrapper.jar`) is not committed, so the repository holds
no generated binary. `gradlew` takes the jar out of the Gradle distribution that
`gradle-wrapper.properties` names (checked against `distributionSha256Sum`) and runs it only if
it has the SHA-256 pinned in `gradle/wrapper/gradle-wrapper.jar.sha256`, which is Gradle's own
published checksum for that version. It refuses a jar that does not match, and a pin whose
version is not the one the properties name. `gradlew.bat` does not fetch: on Windows, run
`./gradlew` once from Git Bash or WSL, or use Android Studio, which reads the properties and
needs no jar.

A wrapper upgrade (Dependabot's pull request, or `./gradlew wrapper --gradle-version <v>`)
changes three things that must all land together:

1. `gradle-wrapper.properties`: `distributionUrl` and `distributionSha256Sum`, as usual.
2. `gradlew` and `gradlew.bat`: Gradle regenerates both from its template, which drops the
   block that fetches and checks the jar (CI's "Gradle wrapper jar" step fails by name when
   `gradlew` is the stock script). Take Gradle's new scripts and put the block back: it is the
   part between the OS detection and "Determine the Java command" in `gradlew`, and the part
   after `:execute` in `gradlew.bat`. `git diff` against the previous version shows both.
3. `gradle-wrapper.jar.sha256`: the new version's checksum and file name, from
   `https://services.gradle.org/distributions/gradle-<v>-wrapper.jar.sha256`, and the URL in the
   comment above it. Until then `gradlew` stops with "The pin is stale".

Do not commit the regenerated `gradle-wrapper.jar` (it is ignored). Delete your local copy after
the upgrade; the next `./gradlew` fetches the new one. `scripts/check-wrapper-pin.sh` checks the
new pin against Gradle's published checksum for that version without running anything; CI runs it
before the first `./gradlew` (it is in the local gate above), and afterwards checks the installed
jar against Gradle's published checksums as well (`gradle/actions/wrapper-validation`).

`dependency-submission.yml` submits the resolved Gradle dependencies to GitHub's dependency graph,
and GitHub's dependency review runs on pull requests. Choosing, pinning and tracking a dependency
follows the organization's
[dependency policy](https://github.com/distronode-corporation/.github/blob/main/GOVERNANCE.md#dependencies).

## Strings

Every user-visible string lives in `l10n/android.toml` (the native scheduling admin's in
`l10n/scheduling.toml`, generated to `values/scheduling.xml` with `--opt name=scheduling`, and the
phone-number screens' in `l10n/numbers.toml`, generated to `values/numbers.xml` with
`--opt name=numbers`), English and (later) Canadian French side by side, with a context (`ctx`),
the screen it appears on, a review tier and, where the
meaning is not obvious, a translator note. Placeholders are named (`{count}`) and declared in
`args` in the order of their `%1$`, `%2$` positions; `l10n.py check` explains any rule a change
breaks. `app/src/main/res/values/strings.xml` is
GENERATED from it and committed; do not edit it by hand. After changing the catalog:

```sh
python3 tools/l10n/l10n.py fmt l10n/android.toml
python3 tools/l10n/l10n.py gen l10n/android.toml --backend android --out l10n/res --opt name=strings
```

Two more catalogs are generated, not edited: `l10n/api_errors.toml` (every error code the server
can send, from `contracts/i18n/api-errors.json`) and `l10n/wire_labels.toml` (labels for the raw
statuses, sentiments and regions the server sends, from `contracts/i18n/wire-vocabulary.json`).
`python3 scripts/l10n-contracts.py` regenerates both, with their Kotlin lookup tables, after the
contract files change; then run `gen` for each with `--opt name=api_errors` and
`--opt name=wire_labels`. Money, dates, durations and numbers go through `l10n/DistrictFormat.kt`,
which is pinned to `contracts/i18n/format-vectors.json`.

`l10n/res/values` and `l10n/res/values-fr-rCA` are symlinks to the main resource directory and to
the French source set (`app/src/l10n-fr/res`, built in unless `-Pdistrict.l10n.fr=false`), so the
one `gen` writes both. French ships from 3.0, and release.yml checks every bundle's own fr-rCA
strings against its `DISTRICT_FRENCH` (`scripts/french-guard.sh`). Debug builds carry
the pseudolocales (en-XA, ar-XB) for finding hard-coded text and truncation on a device.
CI runs `l10n.py check` with the same `--gen` arguments and fails when the
generated file differs from what the catalog produces. Keys are the resource names (`sign_in.action`
generates `sign_in_action`), so a key never changes once code uses it. A test that looks up our
own copy reads it with `str(R.string.x)` (`app/src/test/.../TestStrings.kt`) rather than spelling
the English out, and a stable handle for a test is a `Modifier.testTag`, never a
`contentDescription`, which TalkBack reads aloud.

CI also runs `tools/l10n/frcheck.py all`, the French rules (typography, terms, one French version
of an English string across catalogs), over every catalog; an error fails it, a warning does not.

The French is signed off per release. `i18n/fr-CA/signoff.json` names who signed it off, the
release and commit the catalogs were read at, and the SHA-256 of every catalog in `l10n/`;
`python3 scripts/check-fr-signoff.py` fails, naming each catalog, when one differs, is missing or
is not listed. `release.yml` runs it on a tag, never on pull requests, because catalogs change
between releases. A release whose catalogs changed (French, or English the French follows) needs
the manager's review of the French and a new `signoff.json` before it is tagged.

## API contract fixtures

`contracts/*.json` are generated by the server's test suite and copied here byte for byte.
`contracts/i18n/` is the same arrangement for the localization contracts (`api-errors.json`,
`wire-vocabulary.json`, `format-vectors.json`): the whole set, copied byte for byte, never edited.
They are decoded with `ignoreUnknownKeys = false`, so a new field on the server fails here
until the Kotlin type has it. If you are changing a response type, the fixture change comes
from the maintainers' server repository first. Do not hand-edit a fixture, and do not make the
decoder lenient to get past a failure.

## Style

Kotlin follows detekt's default rules with the deviations in `config/detekt/detekt.yml`,
including the ktlint formatting rules (`./gradlew detekt -PdetektAutoCorrect` fixes most of them) and a
120-character line limit. detekt runs with `maxIssues: 0`, so one finding fails the build, and
Android Lint runs with `abortOnError` and no baseline. `.editorconfig` sets indentation, line
endings and the final newline. Every user-visible string comes from a catalog in `l10n/` (see
[Strings](#strings)), and `zizmor` checks the workflows. CI runs all of it, and a pull
request that fails it does not merge.

## Tests

A pull request that adds or changes functionality adds tests for it to the automated suite, and
a bug fix adds a test that fails without the fix. Tests run on the JVM (JUnit, MockWebServer,
Robolectric with the Compose test rule), never against the real service, with response shapes
from `contracts/` (see [The inner loop](#the-inner-loop)). Aggregate line and branch coverage are
held to the floors in `build.gradle.kts`, which only go up, and CI fails a run that produced no
test results at all. The pull request template asks for the commands you ran.

## Commits and pull requests

Conventional Commits are not required. What is required is that the message says **why**,
not just what; the diff already says what. A good message names the thing that was wrong,
the evidence, and what would have caught it.

Pull requests run `.github/workflows/ci.yml`, the secret scan in
`.github/workflows/gitleaks.yml` and CodeQL, and all of it must be green. A fork's pull request
runs the same CI job: it uses no secrets.

## Releases

Maintainers release by running [`release-tag.yml`](.github/workflows/release-tag.yml) from
`main`, which creates and pushes a signed `v*` tag that equals `versionName`, with a
`CHANGELOG.md` section for that version and its French notes in
`release-notes/fr-CA/<version>.txt` (Google Play takes at most 500 characters of release notes
per language, and the workflow refuses a longer or missing one rather than cut it or fall back
to English; `scripts/release-notes.sh <version> --dir <out>` checks them all),
and starts `.github/workflows/release.yml`, which builds, signs and uploads it to the internal
testing track;
submission for store review runs only with the maintainers' explicit approval, and publishes
the tag's GitHub Release once it has succeeded. No signing key or store credential is stored
in this repository or in GitHub: the `release` environment borrows them from Distronode's
Google Cloud for one run at a time. A fork's pull request never runs either release workflow.
See the README's Releases section for the details.

## Comments

The code comments here explain why a line is the way it is, often because the obvious
alternative was tried and failed. Keep that up: if you change behaviour a comment describes,
change the comment in the same commit, and if you remove a guard, say in the commit message
what made it unnecessary.

## Reporting bugs

Use the bug report form. Include the app version (Android's App info screen shows it), the
device and Android version, and what you expected. Do not paste anything from a real workspace (names, phone
numbers, message content) into a public issue.

For anything security-relevant, do not open an issue. See [SECURITY.md](SECURITY.md).

## Licence of contributions

By contributing you agree that your contribution is licensed under the Apache License 2.0, as
section 5 of [the licence](LICENSE) provides. There is no CLA.

Every commit carries a [Developer Certificate of Origin](https://developercertificate.org/)
sign-off: a `Signed-off-by:` line that matches the commit author's name and email exactly,
apart from letter case. A plain `git commit -s` writes one from your git `user.name` and
`user.email`, so it matches when those are the author's; when they differ, the `dco` check
fails. A commit someone else wrote needs their sign-off, not yours. It certifies that you wrote
the change, or otherwise have the right to submit it under the project's licence. The `dco`
check fails a pull request with a commit that lacks one; to fix your own commits, set
`user.name` and `user.email` to yours and run
`git commit --amend --no-edit --allow-empty -s --reset-author` for the last commit, when it is
the only one without a sign-off, or, when every commit on the branch is yours and none is a
merge, fix them all, where `<base>` is the base commit the failed check prints: run,
if your clone is shallow (`git rev-parse --is-shallow-repository` prints `true`),
`git fetch --unshallow <fork-url> <branch>` with your fork's URL and the pull request's branch,
and go on only once the check above prints `false` (unshallowing from this repository cannot
fetch commits that exist only in your fork), then
`git fetch https://github.com/distronode-corporation/district-android.git <base>`, then
`git rebase --reapply-cherry-picks --empty=keep --exec 'git commit --amend --no-edit --allow-empty -s --reset-author' <base>`
(it keeps a commit even when its patch is already upstream, resets the author of every commit
it replays, and drops merge commits with any change made inside one), then
`git push --force-with-lease=<branch>:<head> <remote> HEAD:<branch>`, where `<remote>` is your
fork's remote and `<head>` the head commit the failed check prints, so the push replaces only
that commit whatever your local branch is called.
Dependabot's commits in its own
pull requests are exempt, and so is a merge commit that only joins its parents, as GitHub's
"Update branch" makes. The organization's
[CONTRIBUTING.md](https://github.com/distronode-corporation/.github/blob/main/CONTRIBUTING.md#sign-off-developer-certificate-of-origin)
has the details.
