package com.aether.app.engineeringlab

import com.aether.app.engineeringlab.release.GradleReleaseParser
import com.aether.app.engineeringlab.release.ReleaseReadiness
import com.aether.app.engineeringlab.security.MapSource
import com.aether.app.engineeringlab.security.SecurityScanEngine
import com.aether.app.engineeringlab.security.Severity
import com.aether.app.engineeringlab.supply.Distribution
import com.aether.app.engineeringlab.supply.SupplyChainAuditor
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
}
