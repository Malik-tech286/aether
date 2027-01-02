package com.aether.app.engineeringlab.supply

import com.aether.app.engineeringlab.security.MapSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SupplyChainAuditorTest {

    private val project = mapOf(
        "gradle/libs.versions.toml" to """
            [versions]
            okhttp = "5.2.1"
            [libraries]
            okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
        """.trimIndent(),
        "app/build.gradle.kts" to """
            dependencies {
                implementation(libs.okhttp)
                implementation("androidx.core:core-ktx:1.17.0")
            }
        """.trimIndent(),
        "package.json" to """
            {
              "name": "demo",
              "license": "MIT",
              "dependencies": { "left-pad": "^1.3.0" }
            }
        """.trimIndent(),
        "package-lock.json" to """
            {
              "lockfileVersion": 3,
              "packages": {
                "": {"name": "demo", "version": "1.0.0", "license": "MIT"},
                "node_modules/left-pad": {"version": "1.3.0", "license": "GPL-3.0"},
                "node_modules/ms": {"version": "2.1.3", "license": "MIT"}
              }
            }
        """.trimIndent(),
        "requirements.txt" to "requests==2.32.3\n",
        "README.md" to "# demo",
    )

    @Test
    fun `discovery reads every build file the project has`() {
        val inventory = SupplyChainAuditor().discover(MapSource(project))

        assertEquals(5, inventory.dependencies.size)
        assertTrue(inventory.dependencies.any { it.name == "com.squareup.okhttp3:okhttp" && it.version == "5.2.1" })
        assertTrue(inventory.dependencies.any { it.name == "androidx.core:core-ktx" })
        val leftPad = inventory.dependencies.first { it.name == "left-pad" }
        assertEquals(Ecosystem.NPM, leftPad.ecosystem)
        assertEquals("the declaration decides the scope", DependencyScope.DIRECT, leftPad.scope)
        assertEquals("the lock file supplies the licence", "GPL-3.0", leftPad.license)
        assertTrue(inventory.dependencies.any { it.name == "requests" && it.ecosystem == Ecosystem.PYTHON })
        assertEquals(5, inventory.filesRead.size)
        assertFalse("README is not a build file", inventory.filesRead.contains("README.md"))
    }

    @Test
    fun `a duplicate coordinate from two files is reported once`() {
        val duplicated = project + ("app/src/main/java/other/build.gradle.kts" to
            """dependencies { implementation("androidx.core:core-ktx:1.17.0") }""")
        val inventory = SupplyChainAuditor().discover(MapSource(duplicated))
        assertEquals(1, inventory.dependencies.count { it.name == "androidx.core:core-ktx" })
    }

    @Test
    fun `audit flags the copyleft dependency and names the obligation`() {
        val auditor = SupplyChainAuditor(Distribution.PLAY_STORE)
        val report = auditor.audit(auditor.discover(MapSource(project)))

        val gpl = report.licenses.first { it.dependency.name == "left-pad" }
        assertEquals(LicenseCategory.STRONG_COPYLEFT, gpl.category)
        assertNotNull(gpl.obligation)
        assertTrue(report.needsAction.isNotEmpty())
        assertTrue("a permissive dependency is not listed", report.licenses.none { it.dependency.name == "ms" })
    }

    @Test
    fun `dependencies without a declared licence produce one aggregate warning, not a wall of unknowns`() {
        val auditor = SupplyChainAuditor(Distribution.PLAY_STORE)
        val report = auditor.audit(auditor.discover(MapSource(project)))

        assertTrue(
            "Gradle coordinates declare no licence offline",
            report.licenses.none { it.dependency.ecosystem == Ecosystem.GRADLE },
        )
        assertTrue(report.warnings.any { it.contains("do not declare a licence") })
    }

    @Test
    fun `a project with no build file says so instead of reporting zero dependencies silently`() {
        val inventory = SupplyChainAuditor().discover(MapSource(mapOf("README.md" to "# demo")))
        assertTrue(inventory.dependencies.isEmpty())
        assertTrue(inventory.warnings.any { it.contains("No Gradle, Maven, npm or Python build file") })
    }

    @Test
    fun `advisories are ordered by severity and counted`() {
        val auditor = SupplyChainAuditor()
        val inventory = auditor.discover(MapSource(project))
        val okhttp = inventory.dependencies.first { it.name == "com.squareup.okhttp3:okhttp" }
        val requests = inventory.dependencies.first { it.name == "requests" }
        val advisories = listOf(
            DependencyAdvisory(requests, listOf(Advisory("GHSA-low", "minor", "LOW"))),
            DependencyAdvisory(okhttp, listOf(Advisory("GHSA-crit", "severe", "CRITICAL"))),
        )

        val report = auditor.audit(inventory, advisories)

        assertEquals(2, report.withAdvisories)
        assertEquals(1, report.criticalAdvisories)
        assertEquals("com.squareup.okhttp3:okhttp", report.advisories.first().dependency.name)
    }

    @Test
    fun `osv request carries only coordinates and versions`() {
        val dependency = Dependency(Ecosystem.GRADLE, "com.squareup.okhttp3:okhttp", "5.2.1", DependencyScope.DIRECT, "app/build.gradle.kts", 12)
        val body = OsvClient.buildQueryBody(listOf(dependency))

        assertTrue(body.contains("\"name\":\"com.squareup.okhttp3:okhttp\""))
        assertTrue(body.contains("\"ecosystem\":\"Maven\""))
        assertTrue(body.contains("\"version\":\"5.2.1\""))
        assertFalse("no file path leaves the device", body.contains("build.gradle"))
        assertFalse(body.contains("app/"))
    }

    @Test
    fun `osv response is mapped back to the dependency that produced it`() = runBlocking {
        val dependencies = listOf(
            Dependency(Ecosystem.NPM, "left-pad", "1.3.0", DependencyScope.DIRECT, "package.json"),
            Dependency(Ecosystem.PYTHON, "requests", "2.32.3", DependencyScope.DIRECT, "requirements.txt"),
        )
        val response = """
            {"results":[
              {"vulns":[{"id":"GHSA-aaaa","summary":"Prototype pollution","database_specific":{"severity":"HIGH"},
                         "affected":[{"ranges":[{"events":[{"introduced":"0"},{"fixed":"1.3.1"}]}]}]}]},
              {}
            ]}
        """.trimIndent()

        val found = OsvClient.parseResponse(response, dependencies)

        assertEquals(1, found.size)
        assertEquals("left-pad", found.first().dependency.name)
        assertEquals("HIGH", found.first().highestSeverity)
        assertEquals("GHSA-aaaa", found.first().advisories.first().id)
        assertEquals("1.3.1", found.first().advisories.first().fixedVersion)
    }

    @Test
    fun `an osv client asks once for a batch and skips dependencies without a version`() = runBlocking {
        var calls = 0
        var lastBody = ""
        val client = OsvClient { _, body ->
            calls++
            lastBody = body
            """{"results":[{},{}]}"""
        }
        val dependencies = listOf(
            Dependency(Ecosystem.NPM, "react", "18.3.1", DependencyScope.DIRECT, "package.json"),
            Dependency(Ecosystem.NPM, "unversioned", null, DependencyScope.DIRECT, "package.json"),
        )

        val result = client.query(dependencies)

        assertEquals(1, calls)
        assertTrue(result.isEmpty())
        assertFalse(lastBody.contains("unversioned"))
    }

    @Test
    fun `a malformed osv response is empty rather than a crash`() {
        val dependencies = listOf(Dependency(Ecosystem.NPM, "react", "18.3.1", DependencyScope.DIRECT, "package.json"))
        assertTrue(OsvClient.parseResponse("not json", dependencies).isEmpty())
        assertTrue(OsvClient.parseResponse("""{"results":[]}""", dependencies).isEmpty())
    }
}
