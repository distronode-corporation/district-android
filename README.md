<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/distronode-logo-dark.png">
  <source media="(prefers-color-scheme: light)" srcset=".github/assets/distronode-logo-light.png">
  <img alt="Distronode" src=".github/assets/distronode-logo-light.png" width="220">
</picture>

# District AI for Android

[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/15873/badge)](https://www.bestpractices.dev/projects/15873)
[![OpenSSF Baseline](https://www.bestpractices.dev/projects/15873/baseline)](https://www.bestpractices.dev/projects/15873)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/distronode-corporation/district-android/badge)](https://scorecard.dev/viewer/?uri=github.com/distronode-corporation/district-android)
[![Latest release](https://img.shields.io/github/v/release/distronode-corporation/district-android?label=release)](https://github.com/distronode-corporation/district-android/releases/latest)
[![License: Apache-2.0](https://img.shields.io/github/license/distronode-corporation/district-android)](LICENSE)
[![CI](https://github.com/distronode-corporation/district-android/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/distronode-corporation/district-android/actions/workflows/ci.yml)

The native Android app for District AI, the AI voice receptionist from
[Distronode](https://distronode.com) that answers a business's phone calls.

<img alt="The Overview on Android, in a fictional review workspace" src="docs/images/overview.png" width="270">

*The Overview, in a fictional review workspace.*

## Quick start

Install it from Google Play and sign in with your District AI account.

<a href="https://play.google.com/store/apps/details?id=com.distronode.districtai"><img alt="Get it on Google Play" src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="66"></a>

Or build and install a debug build from source (JDK 21 and the Android SDK, see
[Requirements](#requirements)):

```sh
./gradlew installDebug    # installs com.distronode.districtai.debug on the connected device
```

**Links:** [Distronode](https://distronode.com) ·
[project page](https://www.distronode.com/open-source/district-android) ·
[Distronode on GitHub](https://github.com/distronode-corporation) ·
[CHANGELOG](CHANGELOG.md) · [ROADMAP](ROADMAP.md) ·
[SECURITY-MODEL](SECURITY-MODEL.md) ·
[GitLab mirror](https://gitlab.com/distronode-corporation/district-android) (read-only mirror;
issues and pull requests live on GitHub)

## What it is

The native client for [District AI](https://www.distronode.com/district-ai), by Distronode. It
is the app published on
[Google Play](https://play.google.com/store/apps/details?id=com.distronode.districtai) as
`com.distronode.districtai`: calls and transcripts, the shared inbox, contacts and their
intelligence dossiers, multi-party rooms, a self-managed softphone that places and answers
calls through Android's Telecom framework, push notifications, and workspace settings.

Kotlin, Jetpack Compose and Material 3, on a small set of Gradle modules. Apache-2.0. It
runs on Android 8.0 (API level 26) and later.

**Languages:** English and Canadian French (fr-CA), since 3.0. The app follows the device's
language or, on Android 13 and later, its own language setting; any French reads in Canadian
French, and every other language in English.

The app is a client of the District AI API. Everything it shows comes from that service, and
signing in needs a District AI account. There is no local server. On `main`, not yet in a
release, the first screens (the workspace list, the Overview, the Inbox, the call log and the
contacts) show their last saved copy, read only, when the device cannot reach the service.

**Without an account with us.** Today this app needs a District AI account to sign in. We
want the District AI apps to work without an account with us too. We have not worked out
what that looks like or whether it can work, and the answer depends on what people would
use them with, so we are asking before we build anything:
[tell us what you would connect them to](https://github.com/distronode-corporation/.github/discussions/1).

## Requirements

- **JDK 21.** AGP 9 needs at least JDK 17 to run; 21 is what the build is developed and
  verified on. The modules compile to Java 11 bytecode.
- **Android SDK** with platform `android-37.1` (compileSdk 37.1) and build tools `37.0.0`.
  `targetSdk` is 36 and `minSdk` is 26. Point the build at the SDK with `ANDROID_HOME` or a
  `local.properties` file containing `sdk.dir=...` (it is gitignored).
- Nothing else. The Gradle wrapper (9.9.3, checksum-pinned) downloads Gradle itself; Android
  Studio is optional. The wrapper jar is not in the repository: the first `./gradlew` takes it
  from the Gradle distribution and checks it against `gradle/wrapper/gradle-wrapper.jar.sha256`
  (it needs `curl` or `wget`, `unzip` or the JDK's `jar`, and `sha256sum` or `shasum`). On
  Windows, run `./gradlew` once from Git Bash or WSL to install the jar; after that
  `gradlew.bat` works.

## Build and test

```sh
./gradlew assembleDebug                      # debug APK: app/build/outputs/apk/debug/
./gradlew testDebugUnitTest                  # every module's unit tests (Robolectric included)
./gradlew detekt lintDebug                   # static analysis and Android Lint
./gradlew :koverLogUnit :koverVerifyUnit     # aggregate coverage and its floors
scripts/verify-release-minification.sh       # R8 release build, serializers retained
```

That is also what CI runs, in one job: see [.github/workflows/ci.yml](.github/workflows/ci.yml)
and [CONTRIBUTING.md](CONTRIBUTING.md).

The debug build installs as `com.distronode.districtai.debug`, so it can sit beside a release
install on the same device.

Every configuration is dependency-locked (`<module>/gradle.lockfile`). Changing a version in
`gradle/libs.versions.toml` does nothing until the lockfiles are regenerated; the command is
in the "Regenerating the lockfiles" note in [build.gradle.kts](build.gradle.kts).

## Layout

```
app/                     The application: screens (ui/), navigation, Telecom and calls,
                         push, app links, sign-in, and the wiring in AppContainer.
core/core-model/         API response and request types, and the contract fixture tests.
core/core-network/       The HTTP client over OkHttp, the API interfaces, and the mapping of
                         the API's error envelopes into one result type.
core/core-auth/          Token storage (Android Keystore) and the refresh coordinator.
core/core-data/          Repositories over core-network, and the active-workspace state.
core/core-designsystem/  Colour, type, shape and the primitive composables. Depends on no
                         other module.
core/core-media/         The LiveKit wrapper behind a CallEngine interface.
build-logic/             Convention plugins shared by every module.
contracts/               API contract fixtures generated by the server (see below).
parity/                  A snapshot of the iOS client's endpoint list (see below).
config/detekt/           detekt configuration.
scripts/                 Verification scripts; see scripts/README.md.
.maestro/                A Maestro smoke flow, run locally with scripts/smoke-emulator.sh.
```

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) describes how the modules fit together.

## The contract gate

This repository has no generated API client and the API has no published schema. What stops a
server-side rename from shipping silently is `contracts/`: JSON bodies produced by the
server's own test suite from its real route handlers, committed here, and decoded in
`:core:core-model` (and a few other modules) with a strict decoder that rejects unknown keys.

The gate has two halves, one in each repository:

1. When a response shape changes on the server, the server's suite fails until its fixture is
   regenerated.
2. When the regenerated fixture lands here, the tests here fail until the Kotlin types match.

The fixtures are generated in the server repository, which is private. Refreshing them is a
maintainer task: regenerate them there, copy the changed `*.json` files into `contracts/`
byte for byte, and update the types (and `ContractManifest`'s expected count, if a fixture was
added) in the same commit. Never edit a fixture by hand, and never relax the strict decoder to
make a failure go away; the failure is the signal.

`parity/EndpointID.swift` does the same job against the iOS client: `EndpointParityTest` diffs
it against this client's API interfaces. [parity/README.md](parity/README.md) says where the
snapshot came from and how to refresh it, or how to test against a live iOS checkout instead.

## Releases

Releases are built, signed and uploaded to Google Play by
[`.github/workflows/release.yml`](.github/workflows/release.yml), from a `v*` tag (tags are
protected: they cannot be moved or deleted) or, for a test build, from a dispatch on `main`.
Every build goes to the internal testing track. Submission for store review is a separate
step that runs only with the maintainers' explicit approval, either in the same run or later
through [`.github/workflows/submit.yml`](.github/workflows/submit.yml); it releases the
already uploaded build to production with per-language release notes: the version's
`CHANGELOG.md` section for en-US, and `release-notes/<language>/<version>.txt` (for example
`release-notes/fr-CA/2.1.txt`, plain text exactly as the store shows it) for every other
language. Every language under `release-notes/` needs a file for each version, and every
language the store listing has needs notes: a missing one stops the release, and English is
never sent in its place. Each language is held to Google Play's 500 characters. Once that submission has succeeded, the same workflow publishes the tag's
[GitHub Release](https://github.com/distronode-corporation/district-android/releases), marked
Latest, with that section and links to the runs that built and submitted it. Releases here are
immutable, so it is published once, complete, and a re-run leaves an existing release alone.

No signing key or store credential is stored in this repository or in GitHub. The jobs run in
a `release` environment that only `main` and `v*` tags can use, and borrow the upload key, the
Google Play publishing credential and the Sentry upload token from Distronode's Google Cloud
for the length of one run, through workload identity federation pinned to this repository,
that environment and those refs. On a tag the workflow refuses to build unless the tag equals
`versionName` and names a commit on `main`, and it checks the release notes before building.

Versions up to and including 1.0 were built and signed on a maintainer's machine before this
workflow existed.

The scripts the workflows run are in `scripts/` (`release-version.sh`, `release-build.sh`,
`release-notes.sh`, `play-publish.sh`, `gsm-secret.sh`, `github-release.sh`), and
`scripts/release-scripts.test.sh` tests them in CI against stubs of the Google APIs and the
`gh` CLI. To build a release yourself, for example
for a fork signed with your own key:

- **versionCode** is `BUILD_NUMBER_OFFSET` (default 4101) plus `git rev-list --count HEAD`, so
  build releases from a full clone, not a shallow one. `app/build.gradle.kts` explains why the
  offset exists.
- **Signing** reads `ANDROID_UPLOAD_KEYSTORE_PATH`, `ANDROID_UPLOAD_KEYSTORE_PASSWORD` and
  `ANDROID_UPLOAD_KEY_ALIAS`: all three, or none for an unsigned build. A partial set fails the
  build.
- **Crash reporting and mapping upload need the Sentry values supplied, because every default
  is empty.** A local release build that should report crashes and upload its ProGuard mapping
  must be given all of these, as Gradle properties (for example in `~/.gradle/gradle.properties`)
  or as environment variables:

  | Gradle property | Environment variable | What it is |
  | --- | --- | --- |
  | `districtSentryDsn` | `DISTRICT_SENTRY_DSN` | The project's DSN, baked into the app. Empty means crash reporting is off. |
  | `districtSentryUrl` | `DISTRICT_SENTRY_URL` | The Sentry host for the organisation's region, e.g. `https://de.sentry.io` for an EU organisation. |
  | `districtSentryOrg` | `DISTRICT_SENTRY_ORG` | The organisation slug the mapping is uploaded to. |
  | `districtSentryProject` | `DISTRICT_SENTRY_PROJECT` | The project slug the mapping is uploaded to. |
  | (none) | `SENTRY_AUTH_TOKEN` | The upload token. With it the mapping and a bundle of the app's and core modules' source (source context) are uploaded; without it the mapping is packaged but not uploaded, and no source is bundled. |

  `release.yml` supplies all five for Distronode's own releases.

  A property wins over its environment variable. A build with no DSN says so in one line
  ("Sentry disabled: ...") when Gradle configures the project. A run that reuses the
  configuration cache skips configuration and so does not repeat the line; build a release with
  `--no-configuration-cache` to be sure of seeing it.

```sh
./gradlew :app:bundleRelease    # app/build/outputs/bundle/release/app-release.aab
```

Keep `app/build/outputs/mapping/release/mapping.txt` from the same build. It is not committed,
and without it release stack traces cannot be read.

### Signed release tags

From the first release made with it, a release tag is created by
[`release-tag.yml`](.github/workflows/release-tag.yml), run by hand from `main` once the version
bump is merged: it checks the version, signs an annotated `vX.Y.Z` tag with
[gitsign](https://github.com/sigstore/gitsign) (keyless Sigstore signing under the workflow's
GitHub OIDC identity, so no signing key exists and no secret is used), verifies it, pushes it,
and starts `release.yml` on it. Earlier tags are annotated but not signed. To verify a tag, with
gitsign installed:

```sh
git fetch --tags https://github.com/distronode-corporation/district-android.git
gitsign verify-tag vX.Y.Z \
  --certificate-identity https://github.com/distronode-corporation/district-android/.github/workflows/release-tag.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

It succeeds only for a tag that this repository's release tag workflow signed on `main`, with
the transparency log entry embedded in the signature. GitHub shows such a tag as unverified
(`bad_cert`), because it does not check Sigstore certificates; `gitsign verify-tag` is the
check.

## What is in this repository

There are no release credentials here, and none in GitHub: no signing key, store credential or
crash reporting token (the release workflow borrows them per run; see Releases). Some values look like credentials and are not. They are listed so nobody has to guess:

- **Firebase client configuration** in `app/src/main/kotlin/.../push/DistrictFirebase.kt`:
  the project id, sender id, the two Android app ids and the Android API key. This is the
  configuration every Firebase app ships inside its APK (normally via `google-services.json`);
  it identifies the project to Google's client SDKs and grants nothing on its own. It is
  included deliberately, and `DistrictFirebaseTest` pins it. A fork that sends push needs its
  own Firebase project and must replace it.
- **The API base URL** (`https://www.distronode.com`) in `app/build.gradle.kts`.
- **Contract fixtures** in `contracts/`, generated from the server's test suite with fictional
  data. They include LiveKit end-to-end-encryption keys that exist only in that test suite and
  protect nothing; see [SECURITY.md](SECURITY.md).

Nothing here is a secret. If you find something that is, report it as described in
[SECURITY.md](SECURITY.md) rather than in an issue.

## Uninstall

Sign out first (Account, Sign out), with the device online, if you want the session ended on
the service as well: the app revokes its refresh token when you sign out. If the service cannot
be reached then, the app signs out on the device and keeps the token to revoke on a later
launch, so uninstalling straight after an offline sign-out leaves that session open until it
expires. Then uninstall it as any other app, from its App info screen, or with adb:

```sh
adb uninstall com.distronode.districtai          # the Google Play build
adb uninstall com.distronode.districtai.debug    # a debug build from this repository
```

Uninstalling removes everything the app keeps on the device: the encrypted tokens and their
Keystore key, the settings, and the saved copies of screens. Your District AI account and
workspace are on the service and are not touched. Deleting the account is a separate step:
the "Delete account" row on the Account screen (the in-app flow is new in 3.4.0, listed in
[CHANGELOG.md](CHANGELOG.md); in 3.3.1 the row opens the deletion page in the browser).

## Contributing, security and conduct

- [CONTRIBUTING.md](CONTRIBUTING.md): the local gate, the rules CI enforces, and how pull
  requests are reviewed.
- [SECURITY.md](SECURITY.md): report vulnerabilities privately, not in an issue.
- [SECURITY-MODEL.md](SECURITY-MODEL.md): what the app protects, from whom, and the tests that
  hold each control.
- [ROADMAP.md](ROADMAP.md): the near-term plan.
- [GOVERNANCE.md](https://github.com/distronode-corporation/.github/blob/main/GOVERNANCE.md):
  how the project is run, its roles, and how it continues, for every Distronode repository.
- [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).
- [SUPPORT](.github/SUPPORT.md): where questions, bugs and account help go.

Questions about a District AI account, number or bill go to
[District AI support](https://www.distronode.com/support).

## License and trademarks

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

District AI, Distronode and the District AI and Distronode logos and app icons are trademarks
of Distronode Corporation. They are not licensed under the Apache License 2.0: a build you
distribute must use its own name, icon and applicationId. [NOTICE](NOTICE) has the details and
the third-party notices.

Google Play and the Google Play logo are trademarks of Google LLC.
