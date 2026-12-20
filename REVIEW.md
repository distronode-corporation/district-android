# Review instructions

Failure in district-android means a signed-in user sees or changes another workspace's data, a token is stored outside the Keystore-encrypted store or reaches a log, or PKCE sign-in can be completed by another app. That's always Important. These are examples, not the whole list.

- A claim about behavior needs a file and a line as evidence.
- If a bug is part of a pattern, say so, so every case gets fixed.
- When `core/core-auth` (Pkce.kt, PkceLoginFlow.kt) changes, check the redirect handling and that the code verifier is sent only in the token exchange and never reaches a log or storage.
- Read SECURITY.md and SECURITY-MODEL.md before judging anything security-shaped; they state what this repo protects.
- Skip lockfiles (but flag a new package, a changed source or integrity, or an install script in one), generated code (the `@generated` string resources in `app/src/main/res/values/`), vendored `third_party/`, and findings that only repeat what a CI check already reports.
- Style and naming are a Nit. Report five of those at most.
