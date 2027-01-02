package com.aether.app.engineeringlab.release

import com.aether.app.engineeringlab.security.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseManagerTest {

    private val buildScript = """
        plugins {
            alias(libs.plugins.android.application)
        }
        android {
            namespace = "com.aether.app"
            compileSdk = 37
            defaultConfig {
                applicationId = "com.aether.app"
                minSdk = 26
                targetSdk = 36
                versionCode = 46
                versionName = "3.4"
            }
            signingConfigs {
                getByName("debug") {
                    enableV1Signing = true
                }
            }
            buildTypes {
                release {
                    signingConfig = signingConfigs.getByName("debug")
                    isDebuggable = false
                    isMinifyEnabled = optimize
                }
                debug {
                    applicationIdSuffix = ".debug"
                }
            }
        }
    """.trimIndent()

    private fun config(text: String = buildScript) = GradleReleaseParser.parse("app/build.gradle.kts", text)

    @Test
    fun `build config is read from the block that owns each assignment`() {
        val parsed = config()

        assertEquals("com.aether.app", parsed.applicationId)
        assertEquals("com.aether.app", parsed.namespace)
        assertEquals(46, parsed.versionCode)
        assertEquals("3.4", parsed.versionName)
        assertEquals(26, parsed.minSdk)
        assertEquals(36, parsed.targetSdk)
        assertEquals(37, parsed.compileSdk)
        assertEquals(".debug", parsed.debugSuffix)
        assertNull("the release suffix must not pick up the debug one", parsed.releaseSuffix)
        assertEquals(11, parsed.defaultConfig["versionCode"]?.line)
    }

    @Test
    fun `release signed with the debug keystore is critical`() {
        val check = ReleaseReadiness.check(config()).first { it.id == "release.debug_signing" }
        assertEquals(Severity.CRITICAL, check.severity)
        assertTrue(check.detail.contains("debug"))
        assertTrue(check.remediation.contains("release keystore"))
        assertTrue("the finding points at the signing line", check.line > 0)
    }

    @Test
    fun `a release without a signing config is critical`() {
        val text = buildScript.replace("""signingConfig = signingConfigs.getByName("debug")""", "")
        val check = ReleaseReadiness.check(config(text)).first { it.id == "release.unsigned" }
        assertEquals(Severity.CRITICAL, check.severity)
    }

    @Test
    fun `debuggable release is critical`() {
        val text = buildScript.replace("isDebuggable = false", "isDebuggable = true")
        val check = ReleaseReadiness.check(config(text)).first { it.id == "release.debuggable" }
        assertEquals(Severity.CRITICAL, check.severity)
    }

    @Test
    fun `a computed minify setting is a note, not a false alarm`() {
        val check = ReleaseReadiness.check(config()).first { it.id == "release.minify_computed" }
        assertEquals(Severity.INFORMATIONAL, check.severity)
    }

    @Test
    fun `minification switched off is a medium finding`() {
        val text = buildScript.replace("isMinifyEnabled = optimize", "isMinifyEnabled = false")
        val check = ReleaseReadiness.check(config(text)).first { it.id == "release.minify_disabled" }
        assertEquals(Severity.MEDIUM, check.severity)
    }

    @Test
    fun `an application id suffix on release is high`() {
        val text = buildScript.replace(
            """signingConfig = signingConfigs.getByName("debug")""",
            """signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".release"""",
        )
        val check = ReleaseReadiness.check(config(text)).first { it.id == "release.application_id_suffix" }
        assertEquals(Severity.HIGH, check.severity)
    }

    @Test
    fun `missing version code and name are reported`() {
        val text = buildScript.replace("versionCode = 46", "").replace("""versionName = "3.4"""", "")
        val ids = ReleaseReadiness.check(config(text)).map { it.id }
        assertTrue(ids.contains("release.version_code"))
        assertTrue(ids.contains("release.version_name"))
    }

    @Test
    fun `a release that is not ready says so, and a clean one does not`() {
        val blocking = ReleaseReadiness.check(config())
        assertTrue("debug signing blocks a release", blocking.any { it.severity == Severity.CRITICAL })

        val fixed = buildScript
            .replace("""signingConfig = signingConfigs.getByName("debug")""", """signingConfig = signingConfigs.getByName("release")""")
            .replace("isMinifyEnabled = optimize", "isMinifyEnabled = true")
        val report = ReleaseReport(config(fixed), ReleaseReadiness.check(config(fixed)))
        assertTrue("a proper release config has no blocking findings: ${report.blocking.map { it.id }}", report.ready)
    }

    @Test
    fun `version bump moves the parts semver expects`() {
        assertEquals("3.4.1", VersionBump.bumpName("3.4", BumpPart.PATCH))
        assertEquals("3.5", VersionBump.bumpName("3.4", BumpPart.MINOR))
        assertEquals("4.0", VersionBump.bumpName("3.4", BumpPart.MAJOR))
        assertEquals("4.0.0", VersionBump.bumpName("3.9.9", BumpPart.MAJOR))
        assertEquals("3.4.2", VersionBump.bumpName("3.4.1", BumpPart.PATCH))
        assertEquals("3.4-beta", VersionBump.bumpName("3.4-beta", BumpPart.VERSION_CODE_ONLY))
    }

    @Test
    fun `a bump plan edits exactly the two version lines`() {
        val parsed = config()
        val plan = VersionBump.plan(parsed, BumpPart.MINOR)

        assertNotNull(plan)
        assertEquals(47, plan!!.versionCode)
        assertEquals("3.5", plan.versionName)
        assertEquals(2, plan.edits.size)

        val updated = VersionBump.apply(buildScript, plan)
        assertTrue(updated.contains("versionCode = 47"))
        assertTrue(updated.contains("""versionName = "3.5""""))
        assertFalse(updated.contains("versionCode = 46"))
        assertEquals("everything else is untouched", buildScript.lines().size, updated.lines().size)
    }

    @Test
    fun `changelog groups conventional commits and keeps untyped ones`() {
        val entries = ChangelogGenerator.parse(
            listOf(
                "feat(security): add manifest analyzer",
                "fix: stop reporting placeholders",
                "docs: explain the OSV lookup",
                "updated the build script",
                "Merge branch 'main' into dev",
            ),
        )

        assertEquals(4, entries.size)
        val markdown = ChangelogGenerator.render("3.5", entries)
        assertTrue(markdown.contains("## 3.5"))
        assertTrue(markdown.contains("### Added"))
        assertTrue(markdown.contains("**security**: add manifest analyzer"))
        assertTrue(markdown.contains("### Fixed"))
        assertTrue(markdown.contains("### Other"))
        assertTrue(markdown.contains("- updated the build script"))
        assertFalse("merge commits are not release notes", markdown.contains("Merge branch"))
    }

    @Test
    fun `an empty changelog says so instead of rendering nothing`() {
        assertTrue(ChangelogGenerator.render("3.5", emptyList()).contains("No changes listed"))
    }

    @Test
    fun `apk entries are grouped by what the bytes are`() {
        val entries = listOf(
            ApkEntry("classes.dex", 3_000_000),
            ApkEntry("classes2.dex", 1_000_000),
            ApkEntry("lib/arm64-v8a/libaether.so", 4_000_000),
            ApkEntry("res/drawable/icon.png", 200_000),
            ApkEntry("assets/model.bin", 1_000_000),
            ApkEntry("META-INF/CERT.RSA", 1_000),
            ApkEntry("AndroidManifest.xml", 20_000),
            ApkEntry("resources.arsc", 500_000),
        )

        val report = ApkAnalyzer.analyze(entries)

        assertEquals(2, report.dexFiles)
        assertEquals(1, report.nativeLibraries)
        assertEquals(8, report.entryCount)
        assertEquals(4_000_000L, report.byCategory["DEX code"])
        assertEquals(4_000_000L, report.byCategory["Native libraries"])
        assertEquals("the largest single entry is the native library", "lib/arm64-v8a/libaether.so", report.largest.first().name)
        assertTrue(report.share("DEX code") > 0.3)
        assertEquals("3.8 MB", ApkSizeReport.human(4_000_000))
        assertEquals("512 B", ApkSizeReport.human(512))
    }

    @Test
    fun `a dedicated release signing config is a note, not a critical`() {
        val text = buildScript.replace(
            """signingConfig = signingConfigs.getByName("debug")""",
            """signingConfig = signingConfigs.getByName("release")""",
        )
        val checks = ReleaseReadiness.check(config(text))

        assertTrue(checks.none { it.id == "release.debug_signing" })
        val note = checks.first { it.id == "release.dedicated_signing" }
        assertEquals(Severity.INFORMATIONAL, note.severity)
        assertTrue(note.remediation.contains("strictRelease"))
    }

    @Test
    fun `a build script with no release block is reported`() {
        val text = """
            android {
                defaultConfig {
                    applicationId = "com.example"
                    versionCode = 1
                    versionName = "1.0"
                }
            }
        """.trimIndent()

        val ids = ReleaseReadiness.check(config(text)).map { it.id }
        assertTrue(ids.contains("release.no_release_block"))
    }

    @Test
    fun `a groovy build script is read with the same checks`() {
        val groovy = """
            android {
                compileSdkVersion 36
                defaultConfig {
                    applicationId "com.example.groovy"
                    minSdkVersion 24
                    targetSdkVersion 34
                    versionCode 7
                    versionName "1.2"
                }
                buildTypes {
                    release {
                        minifyEnabled true
                        shrinkResources true
                        signingConfig signingConfigs.release
                    }
                }
            }
        """.trimIndent()
        val config = GradleReleaseParser.parse("build.gradle", groovy)

        assertEquals(7, config.versionCode)
        assertEquals("1.2", config.versionName)
        assertEquals("com.example.groovy", config.applicationId)
        assertEquals(24, config.minSdk)
        assertEquals(34, config.targetSdk)
        assertEquals(true, config.releaseMinify)
        assertEquals("signingConfigs.release", config.releaseSigning)
        assertTrue(config.hasReleaseBlock)
        val checks = ReleaseReadiness.check(config)
        assertTrue(
            "a groovy release with signing and minification must not report a missing version",
            checks.none { it.id == "release.version_code" || it.id == "release.minify_disabled" },
        )
    }

    @Test
    fun `a release build type declared with create is still found`() {
        val script = """
            android {
                defaultConfig {
                    applicationId = "com.example.created"
                    versionCode = 3
                    versionName = "0.3"
                }
                buildTypes {
                    create("release") {
                        isMinifyEnabled = true
                        signingConfig = signingConfigs.getByName("release")
                    }
                }
            }
        """.trimIndent()
        val config = GradleReleaseParser.parse("build.gradle.kts", script)

        assertEquals(3, config.versionCode)
        assertEquals("release", config.release["signingConfig"]?.blockPath?.lastOrNull())
        assertTrue(config.hasReleaseBlock)
    }

    @Test
    fun `a closing line that closes two blocks does not swallow the next block`() {
        val script = """
            android {
                defaultConfig {
                    versionCode = 5
                    versionName = "0.5"
                } }
                buildTypes {
                    release {
                        isMinifyEnabled = false
                    }
                }
            }
        """.trimIndent()
        val config = GradleReleaseParser.parse("build.gradle.kts", script)

        assertEquals(5, config.versionCode)
        assertEquals(false, config.releaseMinify)
    }

    @Test
    fun `a manifest package that matches the namespace is not a finding`() {
        // applicationId carries a suffix, namespace does not; the manifest names the namespace.
        val script = """
            android {
                namespace = "com.example.app"
                defaultConfig {
                    applicationId = "com.example.app.pro"
                    versionCode = 4
                    versionName = "0.4"
                }
            }
        """.trimIndent()
        val config = GradleReleaseParser.parse("app/build.gradle.kts", script)
            .copy(manifestPackage = "com.example.app")
        val checks = ReleaseReadiness.check(config)

        assertTrue(
            "a namespace that differs from applicationId is legal and must not be reported",
            checks.none { it.id == "release.manifest_package_mismatch" },
        )
    }

    @Test
    fun `a manifest without a package attribute is not a finding`() {
        val config = GradleReleaseParser.parse("app/build.gradle.kts", buildScript)
        assertTrue(ReleaseReadiness.check(config).none { it.id == "release.manifest_package_mismatch" })
    }
}
