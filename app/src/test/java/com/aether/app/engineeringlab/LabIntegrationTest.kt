package com.aether.app.engineeringlab

import com.aether.app.engineeringlab.release.GradleReleaseParser
import com.aether.app.engineeringlab.release.ReleaseReadiness
import com.aether.app.engineeringlab.security.MapSource
import com.aether.app.engineeringlab.security.SecurityScanEngine
import com.aether.app.engineeringlab.security.Severity
import com.aether.app.engineeringlab.supply.Distribution
import com.aether.app.engineeringlab.supply.SupplyChainAuditor
import com.aether.app.engineeringlab.testing.TestRunTracker
import com.aether.app.engineeringlab.workspaces.ChangeComparison
import com.aether.app.engineeringlab.workspaces.WorktreeParsing
import com.aether.app.engineeringlab.eval.Attempt
import com.aether.app.engineeringlab.eval.EvaluationReport
import com.aether.app.engineeringlab.eval.ModelTarget
import com.aether.app.engineeringlab.eval.Ranking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The six systems as one application rather than six projects.
 *
 * The same project tree is read by the security scanner, the supply-chain auditor and the release
 * manager here, which is what the pages do on device. The test pins the facts they have to agree on:
 * one manifest, one application id, one dependency list, and no system inventing a file the others
 * cannot see.
 */
class LabIntegrationTest {

    private val task = com.aether.app.engineeringlab.eval.BenchmarkSuite.tasks.first { it.id == "kotlin-parse" }

    private val goodAnswer = """
        fun parsePort(raw: String): Int? {
            val value = raw.toIntOrNull() ?: return null
            return if (value in 1..65535) value else null
        }
    """.trimIndent()

    private val manifest = """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.app">
            <uses-permission android:name="android.permission.READ_SMS" />
            <application android:allowBackup="true">
                <activity android:name=".Main" android:exported="true" />
            </application>
        </manifest>
    """.trimIndent()

    private val buildScript = """
        plugins { id("com.android.application") }
        android {
            namespace = "com.example.app"
            compileSdk = 36
            defaultConfig {
                applicationId = "com.example.app"
                minSdk = 26
                targetSdk = 36
                versionCode = 12
                versionName = "1.2"
            }
            buildTypes {
                release {
                    isMinifyEnabled = true
                    signingConfig = signingConfigs.getByName("release")
                }
            }
        }
        dependencies {
            implementation("com.squareup.okhttp3:okhttp:5.2.1")
        }
    """.trimIndent()

    private val project = mapOf(
        "app/src/main/AndroidManifest.xml" to manifest,
        "app/build.gradle.kts" to buildScript,
        "app/src/main/java/com/example/Main.kt" to """
            package com.example

            class Main {
                fun token() = "ghp_${"A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"}"
            }
        """.trimIndent(),
        "README.md" to "# Example",
    )

    @Test
    fun `the three engines read one project and agree about it`() {
        val source = MapSource(project)

        val security = SecurityScanEngine(source).scan()
        val inventory = SupplyChainAuditor(Distribution.PLAY_STORE).discover(source)
        val config = GradleReleaseParser.parse(
            "app/build.gradle.kts",
            buildScript,
        ).copy(manifestPackage = "com.example.app")
        val release = ReleaseReadiness.check(config)

        // Security: the exported activity, the SMS permission and the shipped token are all found,
        // and every finding names a file that exists in the project.
        assertTrue(security.findings.any { it.title.contains("exported", ignoreCase = true) })
        assertTrue(security.findings.any { it.title.contains("READ_SMS", ignoreCase = true) })
        assertTrue(security.findings.any { it.severity == Severity.HIGH || it.severity == Severity.CRITICAL })
        val paths = project.keys
        assertTrue(
            "every finding must point at a file the project has",
            security.findings.filter { it.file.isNotBlank() }.all { it.file in paths },
        )

        // Supply: the declared dependency is inventoried once, with no duplicate.
        val coordinates = inventory.dependencies.map { it.name + ":" + it.version }
        assertEquals(listOf("com.squareup.okhttp3:okhttp:5.2.1"), coordinates.distinct())
        assertEquals(coordinates.size, coordinates.distinct().size)

        // Release: the version the build script declares is the one the report shows, and the manifest
        // package agrees with applicationId so no mismatch is reported.
        assertEquals(12, config.versionCode)
        assertEquals("1.2", config.versionName)
        assertFalse(release.any { it.id == "release.version_code" })
        assertFalse(release.any { it.id == "release.manifest_package_mismatch" })

        // Cross-system: the scanner read the same tree the other two engines read, and it read every
        // file rather than stopping at the manifest.
        assertTrue("the scanner must read the whole project", security.filesScanned >= 3)
    }

    @Test
    fun `a manifest package that disagrees with applicationId is caught`() {
        val config = GradleReleaseParser.parse("app/build.gradle.kts", buildScript)
            .copy(manifestPackage = "com.example.legacy")
        val checks = ReleaseReadiness.check(config)
        val mismatch = checks.firstOrNull { it.id == "release.manifest_package_mismatch" }

        assertEquals(Severity.HIGH, mismatch?.severity)
        assertTrue(mismatch!!.detail.contains("com.example.legacy"))
        assertTrue(mismatch.detail.contains("com.example.app"))
    }

    @Test
    fun `workspaces and the test lab describe the same project`() {
        // A worktree listing, a status listing and a test-path listing all come from one project.
        val worktrees = WorktreeParsing.parseWorktreeList(
            """
            worktree /repo
            HEAD 1111111111111111111111111111111111111111
            branch refs/heads/main

            worktree /repo-lab
            HEAD 2222222222222222222222222222222222222222
            branch refs/heads/engineering-lab
            """.trimIndent(),
        )
        val mainStatus = WorktreeParsing.parseStatus(" M app/build.gradle.kts\n?? notes.md\n")
        val labStatus = WorktreeParsing.parseStatus("UU app/build.gradle.kts\n")

        assertEquals(2, worktrees.size)
        assertEquals(listOf("main", "engineering-lab"), worktrees.mapNotNull { it.branchShort })
        assertTrue("the second worktree must be clean of conflicts", mainStatus.none { it.conflicted })
        assertTrue(labStatus.single().conflicted)
        // The same file in both worktrees is the merge conflict a reviewer has to see.
        assertEquals(listOf("app/build.gradle.kts"), ChangeComparison.overlap(mainStatus, labStatus))

        // The test lab reads the same tree: the module it runs is the module those paths belong to.
        val testPaths = listOf(
            "app/src/test/java/com/example/AppTest.kt",
            "app/src/main/java/com/example/App.kt",
        )
        assertEquals(":app", TestRunTracker.moduleOf(testPaths))
        assertEquals(
            listOf("app/build/test-results/testDebugUnitTest"),
            TestRunTracker.resultDirectories(TestRunTracker.modulesOf(testPaths)),
        )
        // And the release manager reads the same build file the worktree status reported as changed.
        assertTrue(mainStatus.any { it.path == "app/build.gradle.kts" })
        val config = GradleReleaseParser.parse("app/build.gradle.kts", buildScript)
        assertEquals(12, config.versionCode)
    }

    @Test
    fun `two providers serving the same model are ranked separately`() {
        val direct = ModelTarget(id = "gpt-5.1-mini", label = "OpenAI", providerId = "openai")
        val gateway = ModelTarget(id = "gpt-5.1-mini", label = "Gateway", providerId = "openrouter")
        val report = EvaluationReport(
            attempts = listOf(
                Attempt(direct, task, ok = true, text = goodAnswer, latencyMs = 400, inputTokens = 1_000, outputTokens = 500),
                Attempt(gateway, task, ok = true, text = goodAnswer, latencyMs = 900, inputTokens = 1_000, outputTokens = 500),
            ),
            startedAtMillis = 0,
            finishedAtMillis = 1,
        )
        val metrics = Ranking.metrics(report)

        assertEquals(2, metrics.size)
        assertEquals(setOf("openai/gpt-5.1-mini", "openrouter/gpt-5.1-mini"), metrics.map { it.model.key }.toSet())
        // Both are priced from the same model table when no provider table overrides them, but each
        // keeps its own latency, so they do not collapse into one row.
        assertTrue(metrics.first { it.model.providerId == "openai" }.averageLatencyMs <
            metrics.first { it.model.providerId == "openrouter" }.averageLatencyMs)
        val ranked = Ranking.rank(metrics)
        assertEquals(2, ranked.size)
        assertEquals("openai", ranked.first().metrics.model.providerId)
    }
}
