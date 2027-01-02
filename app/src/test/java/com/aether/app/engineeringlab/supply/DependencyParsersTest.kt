package com.aether.app.engineeringlab.supply

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DependencyParsersTest {

    private val buildFile = """
        plugins {
            alias(libs.plugins.android.application)
        }
        dependencies {
            implementation("androidx.core:core-ktx:1.17.0")
            implementation(platform("androidx.compose:compose-bom:2026.11.00"))
            testImplementation("junit:junit:4.13.2")
            implementation(libs.okhttp)
            ksp("com.google.devtools.ksp:symbol-processing-api:2.4.10-1.0.31")
        }
    """.trimIndent()

    private val catalog = """
        [versions]
        okhttp = "5.2.1"

        [libraries]
        okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
        coil = { group = "io.coil-kt", name = "coil-compose", version = "3.1.0" }
    """.trimIndent()

    @Test
    fun `gradle coordinates are read with their line numbers`() {
        val dependencies = DependencyParsers.gradle("app/build.gradle.kts", buildFile)

        val core = dependencies.first { it.name == "androidx.core:core-ktx" }
        assertEquals("1.17.0", core.version)
        assertEquals(Ecosystem.GRADLE, core.ecosystem)
        assertEquals(5, core.line)
        assertTrue(dependencies.any { it.name == "androidx.compose:compose-bom" })
        assertTrue(dependencies.any { it.name == "junit:junit" })
        assertTrue(dependencies.any { it.name == "com.google.devtools.ksp:symbol-processing-api" })
    }

    @Test
    fun `version catalog aliases resolve to coordinates and versions`() {
        val parsed = GradleVersionCatalog.parse(catalog)

        val okhttp = DependencyParsers.gradle("app/build.gradle.kts", buildFile, parsed)
            .first { it.name == "com.squareup.okhttp3:okhttp" }
        assertEquals("5.2.1", okhttp.version)
        assertEquals("io.coil-kt:coil-compose", parsed.libraries["coil"]?.module)
        assertEquals("3.1.0", parsed.libraries["coil"]?.version)
        assertEquals("5.2.1", parsed.versions["okhttp"])
    }

    @Test
    fun `unresolved alias is kept as a name rather than invented`() {
        val dependencies = DependencyParsers.gradle("app/build.gradle.kts", buildFile, catalog = null)
        val alias = dependencies.first { it.name.startsWith("libs.") }
        assertNull(alias.version)
    }

    @Test
    fun `maven pom dependencies are read`() {
        val pom = """
            <project>
              <dependencies>
                <dependency>
                  <groupId>com.squareup.okio</groupId>
                  <artifactId>okio</artifactId>
                  <version>3.9.1</version>
                </dependency>
                <dependency>
                  <groupId>org.jetbrains.kotlin</groupId>
                  <artifactId>kotlin-stdlib</artifactId>
                  <scope>test</scope>
                </dependency>
              </dependencies>
            </project>
        """.trimIndent()

        val dependencies = DependencyParsers.mavenPom("pom.xml", pom)

        assertEquals(2, dependencies.size)
        assertEquals("com.squareup.okio:okio", dependencies.first().name)
        assertEquals("3.9.1", dependencies.first().version)
        assertNull(dependencies[1].version)
    }

    @Test
    fun `npm package json reads each dependency section`() {
        val json = """
            {
              "name": "demo",
              "license": "MIT",
              "dependencies": {
                "react": "^18.3.1",
                "axios": "1.7.2"
              },
              "devDependencies": {
                "typescript": "~5.6.2"
              }
            }
        """.trimIndent()

        val dependencies = DependencyParsers.npmPackageJson("package.json", json)

        assertEquals(3, dependencies.size)
        assertEquals("18.3.1", dependencies.first { it.name == "react" }.version)
        assertEquals("5.6.2", dependencies.first { it.name == "typescript" }.version)
        assertEquals(Ecosystem.NPM, dependencies.first().ecosystem)
    }

    @Test
    fun `npm lock file yields transitive dependencies`() {
        val lock = """
            {
              "lockfileVersion": 3,
              "packages": {
                "": {"name": "demo", "version": "1.0.0"},
                "node_modules/react": {"version": "18.3.1", "license": "MIT"},
                "node_modules/loose-envify": {"version": "1.4.0"}
              }
            }
        """.trimIndent()

        val dependencies = DependencyParsers.npmPackageLock("package-lock.json", lock)

        assertEquals(2, dependencies.size)
        assertTrue(dependencies.all { it.scope == DependencyScope.TRANSITIVE })
        assertEquals("1.4.0", dependencies.first { it.name == "loose-envify" }.version)
        assertEquals("MIT", dependencies.first { it.name == "react" }.license)
    }

    @Test
    fun `requirements txt skips comments options and extras`() {
        val text = """
            # runtime
            requests==2.32.3
            flask[async]>=3.0.0
            -r other.txt
            -e git+https://example.com/pkg.git#egg=pkg
            numpy
        """.trimIndent()

        val dependencies = DependencyParsers.requirementsTxt("requirements.txt", text)

        assertEquals(listOf("requests", "flask", "numpy"), dependencies.map { it.name })
        assertEquals("2.32.3", dependencies.first().version)
        assertEquals("3.0.0", dependencies[1].version)
        assertNull(dependencies[2].version)
    }

    @Test
    fun `pyproject dependencies are read`() {
        val text = """
            [project]
            name = "demo"
            dependencies = [
              "httpx>=0.27.0",
              "pydantic==2.9.2",
            ]
        """.trimIndent()

        val dependencies = DependencyParsers.pyprojectToml("pyproject.toml", text)

        assertEquals(2, dependencies.size)
        assertEquals("httpx", dependencies[0].name)
        assertEquals("0.27.0", dependencies[0].version)
        assertEquals("2.9.2", dependencies[1].version)
    }

    @Test
    fun `package urls follow the purl shape`() {
        val gradle = Dependency(Ecosystem.GRADLE, "com.squareup.okhttp3:okhttp", "5.2.1", DependencyScope.DIRECT, "f")
        val npm = Dependency(Ecosystem.NPM, "react", "18.3.1", DependencyScope.DIRECT, "f")
        val pypi = Dependency(Ecosystem.PYTHON, "requests", null, DependencyScope.DIRECT, "f")

        assertEquals("pkg:maven/com.squareup.okhttp3:okhttp@5.2.1", gradle.purl)
        assertEquals("pkg:npm/react@18.3.1", npm.purl)
        assertEquals("pkg:pypi/requests", pypi.purl)
    }

    @Test
    fun `ranges are reduced to the version an advisory keys on`() {
        assertEquals("18.3.1", DependencyParsers.cleanRange("^18.3.1"))
        assertEquals("1.2.3", DependencyParsers.cleanRange("~1.2.3"))
        assertEquals("2.0.0", DependencyParsers.cleanRange(">=2.0.0"))
    }
}
