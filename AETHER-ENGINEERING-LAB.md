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

## System 6 — Aether Release Manager (implemented, read-only)

Package: `com.aether.app.engineeringlab.release`, page inside the Engineering Lab section.

- `GradleReleaseParser` reads the Android module build script without evaluating it: namespace,
  applicationId, versionCode, versionName, minSdk, targetSdk, compileSdk, and the assignments inside
  `buildTypes.release` and `buildTypes.debug`, each with its line number and block path.
- `ReleaseReadiness` checks what makes a release unsafe: release signed with the debug keystore
  (critical), no signing config (critical), debuggable release (critical), an applicationIdSuffix on
  release (high), minification off (medium), missing versionCode or versionName (high/medium), a
  non-numeric versionName (low), namespace and applicationId differing (informational). A setting
  that is computed at configure time (`isMinifyEnabled = optimize`) is reported as informational
  rather than as a false alarm.
- `VersionBump` produces a plan, not an edit: the next versionCode, the next versionName for
  patch/minor/major, and the exact line edits that would produce them. `VersionBump.apply` is a pure
  function the caller can use after the user confirms; the page itself writes nothing.
- `ChangelogGenerator` turns commit subjects into grouped Markdown release notes.
- `ApkAnalyzer` breaks an APK's zip entry table into DEX code, native libraries, resources, assets,
  signature files, manifest and resource table, with the largest entries and human-readable sizes.

Tests: `app/src/test/java/com/aether/app/engineeringlab/release` — 15 JUnit tests covering block
attribution, every readiness rule (including the computed-setting case), the ready/blocked verdict,
version bump arithmetic and its exact edits, changelog grouping and the APK size breakdown.

### Not implemented in System 6 yet, and shown as such

The page does not offer controls for these, because the code behind them is not written:
- Running an APK/AAB build and reporting its result (needs the Android toolchain; that belongs to the
  separate build stage).
- APK signature verification (needs `apksigner`), and package-name verification of a built APK
  (needs its binary manifest).
- A changelog read from `git log` in the app (the generator exists and is tested; the page does not
  yet have a git-log source wired to it).
- APK size analysis of a real APK (the analyzer is implemented and tested; the page has no file
  picker for an APK yet).

## UI map (page, navigation, controls, backend call)

| System | Navigation | Page | Controls and the call behind each |
| --- | --- | --- | --- |
| Lab dashboard | sidebar tile "Aether Lab" in the Tools row; route `engineering-lab?session=&project=` | dashboard | each card opens its system; card line shows the newest counts from `EngineeringLab.summary` |
| S1 Security Center | dashboard card | Security Center | "Scan project" → `EngineeringLab.scanSecurity`; severity chips and search filter in place; tapping a finding opens the file at its line; JSON / HTML → `exportSecurity` then the system share sheet |
| S3 Supply Chain | dashboard card | Supply Chain | "Scan dependencies" → `scanSupply`; "Check advisories" → `checkAdvisories` (the only network call, disclosure printed beside it); CycloneDX / SPDX → `exportSbom` |
| S2 Test Lab | dashboard card | Test Lab | "Discover tests" → `discoverTests`; "Run unit tests" → `runUnitTests` (the project's own `:app:testDebugUnitTest`, then JUnit XML read back); failures, diagnostics and notes rendered |
| S5 Model Eval | dashboard card | Model Evaluation | tap a provider to select it; "Run benchmark" → `runEvaluation` (real provider calls) → `rankEvaluation`; live "%d / %d calls" counter |
| S6 Release Manager | dashboard card | Release | "Check release config" → `scanRelease`; Patch/Minor/Major → `planVersionBump` (preview only, states that nothing is written) |

Loading, empty and error states exist on every page: a progress indicator with a live file counter
during a scan, an explanatory empty state before the first run, and the error text from the failed
call rendered in the error colour. The four systems that have not landed yet are shown disabled with
"Not yet" instead of dead controls.

## System 4 — Aether Isolated Agent Workspaces (implemented)

Package: `com.aether.app.engineeringlab.workspaces`, page inside the Engineering Lab section.

- `WorktreeParsing` reads `git worktree list --porcelain` (path, HEAD, branch, bare, detached,
  locked, prunable) and `git status --porcelain` (staged, untracked, renamed, deleted, and the seven
  unmerged pairs that mean a conflict), plus `--left-right --count` for ahead/behind.
- `WorkspaceSafety` is the rule layer every destructive action goes through: removing a worktree is
  refused while it has uncommitted changes, conflicts or a lock, and the refusal carries the count
  and the way out; an unreadable worktree is refused even with force; a branch cannot be deleted
  while a worktree has it checked out; a merge is refused while the workspace is dirty or behind its
  base.
- `WorktreeCommands` builds every git command with POSIX single-quote escaping, so a branch name or
  path containing spaces, quotes or `$(...)` cannot become a second command. Branch names are
  slugged from the task and de-duplicated; new worktrees are created beside the repository, never
  inside it.
- `ChangeComparison` compares two worktrees' change sets and names the files both touch, which is
  where a merge will conflict.
- The page lists worktrees with their state, creates one on a new branch from a task name, and
  removes one through a confirmation dialog. A refused removal shows the reason and offers force as
  a separate choice.

Tests: `app/src/test/java/com/aether/app/engineeringlab/workspaces` — 15 JUnit tests covering
porcelain parsing, conflict pairs, state labels, every safety rule (including force and unreadable),
command quoting against an injection attempt, branch-name de-duplication, worktree path placement,
ahead/behind parsing and change comparison.

Known limits: only `git` operations that need no network are used (no fetch, no push, no PR); a
merge or rebase is not executed from the page yet, it only reports whether one is safe; worktrees on
an SSH host depend on the host's git version supporting `--porcelain`.

## System 5 — Aether Model Evaluation Lab (implemented)

Package: `com.aether.app.engineeringlab.eval`, page inside the Engineering Lab section.

- `BenchmarkSuite`: five identical tasks every model receives (safe Kotlin parsing, error handling,
  SQL injection avoidance, coroutine cancellation, emitting one tool call as JSON), each with
  objective required and forbidden signals.
- `CodeScorer`: scores an answer from those signals plus placeholder, debug-print and hedging checks.
  It is labelled a heuristic everywhere: it cannot tell whether code compiles.
- `ToolCallParser`: extracts a tool call from a plain or fenced JSON answer and reports validity.
- `CostModel`: price per million tokens for the models it knows, and null for the ones it does not,
  so an unknown price never becomes a fake zero.
- `EvaluationRunner`: one call per model/task pair through the `ModelCaller` interface, recording a
  failed call as a failed attempt instead of aborting the run.
- `Ranking`: quality 50%, success 20%, latency 15%, cost 15%, with a component dropped and the rest
  re-normalised when its input is missing, and a deterministic tie-break by model id.

Tests: `app/src/test/java/com/aether/app/engineeringlab/eval` — 11 JUnit tests covering scoring
signals and penalties, tool-call parsing, cost arithmetic including unknown models, a runner with a
failing model, ranking order and determinism, the missing-cost case and the suite's own shape.

`ProviderModelCaller` is the real caller: it resolves the selected provider from
`ProviderRepository.providers`, takes the key through `effectiveApiKey`/`apiKey`, and streams one
answer per task through `ProviderFactory.create(config).streamChat(...)`, so the lab measures the
same connection the chat uses (base URL, protocol, key rotation, proxy). Text deltas are joined, and
`StreamEvent.Usage` supplies the token counts the cost estimate needs. A provider failure is recorded
as a failed attempt with the provider's own error text, which the provider layer already redacts.

The page lists the configured providers with a tap to select, runs the suite against the selection
with a live call counter, and shows the ranking with success count, quality, average latency, tool
format rate and estimated cost. Empty state when no provider exists, error state when a run throws.

## System 2 — Aether Android Test Lab (implemented)

Package: `com.aether.app.engineeringlab.testing`, page inside the Engineering Lab section.

- `TestDiscovery` finds the unit and instrumentation sources the project already has, and states that
  instrumentation tests need a device or emulator rather than implying a run.
- `runUnitTests` runs the module's own `:app:testDebugUnitTest` through the existing shell router, then
  reads the JUnit XML Gradle writes under `app/build/test-results/testDebugUnitTest` and merges it. A
  task that fails before writing results is reported with the tail of its output instead of an empty
  green run.
- `JUnitXmlParser` reads `testsuite`/`testcase`/`failure`/`error`/`skipped`, by attribute name, and
  keeps failure messages.
- `BuildLogParser` reads Kotlin (`e:`/`w:` with file:line:column), javac (`File.java:12: error:`) and
  Gradle's `What went wrong:` sections.
- `CrashDetector` reads `FATAL EXCEPTION` blocks from logcat, with the process name and frames. A
  logged-but-handled exception is not a crash.

Tests: `app/src/test/java/com/aether/app/engineeringlab/testing` — 11 JUnit tests covering JUnit XML
(single, multi-suite, merged, empty), failure-message extraction, Kotlin and javac diagnostics, Gradle
failure sections, crash detection (including the logcat-tagged stack form), and discovery.

Known limits: the page does not run instrumentation tests, does not start an emulator, and does not
capture logcat by itself — those need a device. Logcat parsing is implemented and tested, but nothing
in the app feeds it yet, and the page says so instead of showing an empty crash section.

## Fix pass (January 1, 2027)

Defects found by review and fixed, each with a regression test:

Model Evaluation
- `EvaluationRunner` and `ProviderModelCaller` swallowed `CancellationException`, so cancelling a run
  recorded fake failures and kept the loop going. Both rethrow now.
- Results were keyed by model id only, so two providers serving the same model merged into one row.
  `ModelTarget.key` is provider-scoped and used for grouping, metrics and tie-breaks.
- `CostModel` matched the first containing key, so `gpt-5-mini` was priced as `gpt-5` and
  `gpt-4.1-mini` as `gpt-4.1`. Longest key wins; prices carry the date they were read.
- Llama and Qwen were priced at zero. A locally hosted model has no price here instead of a made-up
  free one.
- Ranking summed weights without renormalising, so a model missing cost or latency was scored on a
  smaller denominator.

Security Center
- A scan reported the scanner's own rule tables as findings. `excludePathFragments` excludes the
  lab's security package, and the app passes it.
- `WorkspaceDocumentsProvider` was reported as a high-severity exported provider. Permissions only the
  platform or a signature-matched app can hold (MANAGE_DOCUMENTS, every BIND_*) are now recognised,
  and the standard DocumentsProvider pattern is informational.
- An exported component guarded by a signature permission was called unguarded. Fixed by the same
  permission check.
- `setSSLSocketFactory` matched two rules and produced two findings for one line.

Test Lab
- A failed or never-started run displayed the previous run's green report. The command clears
  `app/build/test-results/testDebugUnitTest` first, and `TestRunTracker` decides the outcome from the
  exit code, timeout, cancellation and the summary written by this run (RUNNING/PASSED/FAILED/
  CANCELLED/NO_RESULTS).
- Each run now carries an id, and the page shows the tracker's own wording, which never claims a pass.

Workspaces
- SSH workspaces were refused with a message about a device workspace. `WorkspaceCapabilities`
  resolves the working directory for device, SSH and file-picker workspaces, and says the real reason
  when commands cannot run.

Release
- `buildTypes.release` now signs through its own `signingConfigs.release`; `-PstrictRelease` makes a
  missing release keystore a build error instead of a silent fallback.
- The Release Manager no longer reports a dedicated release config as debug signing; it reports which
  environment variable decides the keystore.

Privacy and security
- `PRIVACY.md` and `SECURITY.md` now state what the lab sends (osv.dev coordinates only, benchmark
  prompts to the configured providers) and why the accepted settings are accepted.

## Final release pass (2027-01-02)

Everything below was found by reading the code and proved by a unit test that fails without the fix.
171 unit tests run and pass on a plain JVM (`kotlinc` + JUnit); the Android layer itself cannot be
built in this environment and is not claimed as tested (see "What is not verified").

Test Lab
- A multi-module run cleared only `app/build/test-results` and read only `app/`, so a module such as
  `core/data` was reported as NO_RESULTS while its XML sat on disk. The clear now covers every
  results directory (`find`), and each module's XML is read.
- The Gradle task path kept its project separators (`:core:data:testDebugUnitTest`); building it from
  a filesystem path produced `:core/data:...`, which Gradle rejects.
- `CrashDetector` was written, tested and unreachable. The page now has a logcat field and an
  "Analyze crashes" button, which is what the system's own subtitle already promised.

Model Evaluation
- A provider that never answered stalled the whole run. Each call now has a 120 s timeout and is
  recorded as a failed attempt.
- A model whose price is unknown was scored on a smaller denominator (cost dropped), which ranked it
  above an identical priced model. It is charged the median known price instead.

Workspaces
- `WorktreeParsing.parseAheadBehind` was never called, so branch, ahead and behind were always empty.
  `listWorktrees` now fills them from `git rev-list --left-right --count <branch>...@{upstream}`.

Release Manager
- Groovy build scripts (`build.gradle`) were read as if they used the Kotlin DSL, so a Groovy module
  reported a missing versionCode and no minification. `key value` assignments, legacy key names
  (`minSdkVersion`, `minifyEnabled`, `debuggable`) and `create("release") { }` blocks are now parsed,
  and a closing line that closes two blocks no longer swallows the next block.
- The module's `AndroidManifest.xml` is read too: a `package` attribute that disagrees with
  `applicationId` is a HIGH finding.
- `ApkAnalyzer` and `ChangelogGenerator` were written, tested and unreachable, so the page's "size"
  promise and `ReleaseReport.apkSize`/`changelog` were always empty. A scan now reads the newest APK
  the build left in the workspace (its zip entry table only, no SDK) and the page has a Changelog
  button that renders release notes from `git log`.

Lab pages
- Results were held in `remember`, so a rotation or theme change threw away a finished scan.
  `LabStateCache` keeps the newest result per page and workspace for the life of the process.
  Nothing is written to disk, so a restart starts clean.

Integration
- `LabIntegrationTest` runs the security scanner, the supply-chain auditor and the release manager
  over one project tree and pins what they must agree on: findings point at real files, one inventory
  entry per declared dependency, the version the build script declares, a matching manifest package.

## What is not verified

- No Debug or Release APK, no `lint`, no instrumented test and no Gradle task has run: this
  environment has no Android SDK, NDK, adb or emulator, and its JVM is 11, which Gradle refuses.
  Every Android-layer claim in this file is a statement about the code, not a test result.
- The Compose screens have not been rendered. Their layout, dark-mode behaviour and responsive
  behaviour are unverified.
- SSH execution from the device is unverified: the command construction is unit tested, the host is
  not reachable from here.
- The Test Lab cannot cancel a running Gradle task from the page; a run stops at its 15 minute limit.

## Review round 2 (2027-01-02)

Verified by a real CI build (GitHub Actions, JDK 21, NDK 27.2.12479018) after the first
`assembleRelease` attempt failed on signing and a second failed on a resource escape:

Test Lab
- Tests in the root project are their own module (`:`), with the root task and the root results
  directory; they used to be dropped and sent to `:app`.
- A report that exists but holds no test case is `NO_RESULTS`, and `FAILED` when the exit code
  failed. Only a report with real passes is `PASSED`.
- `TestLabSnapshot.moduleSummaries` keeps each module's summary next to the run id.

Model Evaluation
- `ModelMetrics.usageAttempts` / `usageComplete`: a total over a subset of calls is no longer
  presented as the model's total, and `estimatedCostUsd` stays null until usage is complete.
- `CostModel` takes a provider table consulted before the model table.
- `ToolCallParser` parses JSON (kotlinx.serialization) and rejects trailing text, a non-string name,
  an arguments value that is not an object, and a non-object root.

Release Manager
- The manifest package is compared with the namespace, which is what the attribute means; an
  applicationId that differs from the namespace is legal and no longer reported as a blocker.

Integration
- `LabIntegrationTest` now also covers Workspaces (worktree parsing, conflict overlap, module
  attribution) and Model Evaluation (two providers serving one model id stay separate rows).
