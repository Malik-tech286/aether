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

### Dependency vulnerability checks

The master prompt lists dependency vulnerability checks inside System 1. They are implemented in
System 3 (the OSV advisory check below) rather than duplicated in the Security Center report: one
audit, one place to read it. The Security Center page does not claim a dependency check it does not
run itself.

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

## System 3 — Aether Supply Chain Auditor (implemented)

Package: `com.aether.app.engineeringlab.supply`, page inside the Engineering Lab section.

Discovery reads the build files the project already has, without running Gradle, npm or pip:

| File | What is read |
| --- | --- |
| `build.gradle(.kts)`, `settings.gradle(.kts)` | `implementation`, `api`, `ksp`, `kapt`, `classpath`, test variants, `platform(...)` coordinates |
| `gradle/libs.versions.toml` | version aliases and `libs.*` accessors resolved to coordinates |
| `pom.xml` | Maven dependencies and scopes |
| `package.json` | dependencies, devDependencies, peerDependencies, optionalDependencies |
| `package-lock.json` | resolved transitive tree with each entry's own version and licence |
| `requirements.txt` | pinned and ranged Python dependencies |
| `pyproject.toml` | `[project] dependencies` |

What it does with them:

- Direct and transitive dependencies are separated, and a declaration plus its lock entry merge into
  one row (the declaration decides the scope, the lock entry supplies the resolved version and
  licence).
- Versions managed elsewhere are reported as unknown rather than invented.
- Licences are classified (public domain, permissive, weak copyleft, strong copyleft, network
  copyleft, proprietary, unknown) and each class carries a concrete obligation for the distribution
  channel. A Maven or Gradle coordinate declares no licence offline, so those are counted in one
  aggregate note instead of 50 "unknown" rows.
- SBOM export as CycloneDX 1.5 and SPDX 2.3, byte-stable for the same inventory, with package URLs
  and no project file paths.
- The advisory check queries osv.dev in one batch. The request body is built by
  `OsvClient.buildQueryBody` and contains package name, version and ecosystem only; it is a separate
  button with that disclosure printed next to it, and a scan never uses the network.

Tests: `app/src/test/java/com/aether/app/engineeringlab/supply` — 33 JUnit tests covering every
parser, version-catalog resolution, licence classification and obligations, CycloneDX/SPDX shape and
escaping, inventory merge, aggregate licence note, advisory ordering, the OSV request body (asserting
no path or file name is included) and a malformed response.

Known limits for this system: no POM or metadata fetch, so Maven licences are unknown offline; npm
lock v1 (`dependencies` tree) is not parsed; Python extras and markers are ignored; advisories are
per declared version, not per resolved graph.
