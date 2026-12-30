# Aether Engineering Lab

A section inside Aether's existing navigation that hosts six engineering systems, each running on
the project the user has open, on the device. Nothing is uploaded to a server.

Status of this file: it describes what is implemented and what is not. A system is listed as
implemented only when its logic has unit tests that run.

## System 1 — Aether Security Center (implemented, with one gap)

Package: `com.aether.app.engineeringlab.security`, UI: `com.aether.app.ui.engineeringlab`.

Checks that run:

| Check | Rule ids | Severity model |
| --- | --- | --- |
| Committed secrets and credentials | `secret.*` (19 provider shapes + 2 generic assignment rules) | Critical / High / Medium |
| Private key blocks | `secret.private_key_block` | Critical |
| AndroidManifest exposure | `manifest.debuggable`, `manifest.cleartext_traffic`, `manifest.allow_backup`, `manifest.exported_without_permission`, `manifest.provider_uri_grants`, `manifest.exported_not_declared`, `manifest.no_network_security_config` | Critical / High / Low / Informational |
| Dangerous permissions | `permission.<NAME>` from `PermissionCatalog` | High / Medium / Low |
| WebView configuration | `webview.*` (11 rules: JS bridge, file-URL access, mixed content, SSL error proceed, safe browsing, password saving, JS enabled, DOM storage, remote load) | Critical / High / Medium / Low / Informational |
| HTTP and TLS configuration | `network.*` (trust-all certificates, accept-all hostname verifier, custom trust manager, cleartext URLs and sockets, global verification override) | Critical / Medium |

Design decisions that keep the report usable:

- Every finding carries a file and a line number, so tapping it opens the file at that line.
- A credential is never written into a finding. `SecretScanner.redact` keeps a recognised provider
  prefix (so the user knows what to rotate) and replaces the rest with the value length and a
  SHA-256 fingerprint. JSON and HTML reports therefore never contain a live secret.
- Placeholders, runtime lookups (`System.getenv`, `BuildConfig`, `${...}`), repeated characters and
  monotonic filler (`abcdefgh`, `12345678`) are filtered before a rule can fire.
- Findings carry a confidence: Confirmed (provider-issued shape), Likely (generic value with high
  entropy), Needs review (heuristic). A heuristic hit is never presented as a proven vulnerability.
- Findings inside test and fixture trees are demoted one severity step and marked Likely, so a scan
  of the whole project does not read as a live incident. `com/example/...` is a package name, not a
  fixture, and is treated as production code.
- Reports are written as JSON and as a self-contained dark HTML page with no external assets, and
  handed to the system share sheet through the app's existing FileProvider (`cacheDir/shared`).

### Gap in System 1

"Dependency vulnerability checks" from the master prompt is **not implemented yet**. It belongs to
the same OSV client that System 3 (Supply Chain Auditor) needs, so it will be wired into the
Security Center when System 3 lands. Until then the Security Center does not report dependency
CVEs, and the UI does not pretend it does.

### Tests

`app/src/test/java/com/aether/app/engineeringlab/security` — 56 JUnit tests covering: rule hits and
line numbers, redaction (no secret in the evidence), placeholder and filler filtering, entropy,
manifest parsing (exported components, permissions, backup, cleartext), WebView and network rules,
JSON/HTML escaping, report ordering, de-duplication, test-tree demotion, and the directory walker
(skips build output, VCS internals, binary files and oversized files).

Run them on a machine with the Android toolchain:

    ./gradlew :app:testDebugUnitTest --tests 'com.aether.app.engineeringlab.*'

## Known limitations

1. The Android-facing code (UI, navigation, `AppContainer` wiring, the workspace adapter) was not
   compiled or run in the environment where this work was done: that machine has JDK 11, no Android
   SDK, no NDK and 1 GB of RAM, while this project needs JDK 21 plus SDK 37. The pure-Kotlin core
   was compiled and its 56 tests were executed there; the Android layer is written against the
   project's existing APIs and must be compiled by CI before it counts as working.
2. The Security Center flags its own rule definitions when it scans this project: the rules are
   strings that contain the very patterns they look for. Those findings are in
   `engineeringlab/security/NetworkAudit.kt` and are self-evidently rule text.
3. The manifest analyzer is a tag scanner, not a full XML parser: attributes split across lines are
   handled, but a `>` inside a quoted attribute value would end the tag early. Android manifests do
   not normally contain one.
4. Secret rules are shape-based. A credential in a format no rule knows is not reported.
