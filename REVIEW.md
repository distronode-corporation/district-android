# Review instructions

Failure in district-android means a signed-in user sees or changes another workspace's data, a token is stored outside the Keystore-encrypted store or reaches a log, or PKCE sign-in can be completed by another app. That's always Important.

- A claim about behavior needs a file and a line as evidence.
- If a bug is part of a pattern, say so, so every case gets fixed.
- When `core/core-auth` (Pkce.kt, PkceLoginFlow.kt) changes, check the redirect handling and that the code verifier never leaves the process.
- Read SECURITY.md before judging anything security-shaped; it states what this repo protects.
- Skip lockfiles, generated code (the `@generated` string resources in `app/src/main/res/values/`, `contracts/*.json`), vendored `third_party/`, and anything CI already checks.
- Style and naming are a Nit. Report five of those at most.
