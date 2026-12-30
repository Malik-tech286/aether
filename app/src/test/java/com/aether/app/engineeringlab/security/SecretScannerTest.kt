package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretScannerTest {

    private val scanner = SecretScanner()

    @Test
    fun `provider token is reported as critical with its line number`() {
        val token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"
        val file = SourceFile(
            "app/src/main/java/com/example/Keys.kt",
            """
            package com.example
            // a comment
            val token = "$token"
            """.trimIndent(),
        )

        val findings = scanner.scan(file)
        val hit = findings.firstOrNull { it.ruleId == "secret.github_token" }

        assertNotNull("the GitHub token rule must fire", hit)
        assertEquals(Severity.CRITICAL, hit!!.severity)
        assertEquals(3, hit.line)
        assertEquals("app/src/main/java/com/example/Keys.kt:3", hit.location)
        assertEquals(Confidence.CONFIRMED, hit.confidence)
    }

    @Test
    fun `the credential value never reaches the finding`() {
        val token = "ghp_" + "Z9y8X7w6V5u4T3s2R1q0P9o8N7m6L5k4J3i2"
        val file = SourceFile("Keys.kt", """val token = "$token"""")

        val hit = scanner.scan(file).first { it.ruleId == "secret.github_token" }

        assertFalse("evidence must not contain the secret", hit.evidence.contains(token))
        assertTrue("the provider prefix stays so the user knows what to rotate", hit.evidence.contains("ghp_"))
        assertTrue("a fingerprint identifies the value without revealing it", hit.evidence.contains("sha256:"))
    }

    @Test
    fun `placeholders and runtime references are not reported`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Config.kt",
            """
            val a = "YOUR_API_KEY_HERE"
            val apiKey = "change_me"
            val secret = System.getenv("API_SECRET")
            val token = "${'$'}{BuildConfig.TOKEN}"
            val password = "password"
            """.trimIndent(),
        )

        val generic = scanner.scan(file).filter { it.ruleId.startsWith("secret.generic") }

        assertTrue("templates are not credentials: ${generic.map { it.evidence }}", generic.isEmpty())
    }

    @Test
    fun `a high entropy assignment is reported as a review-level medium`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Api.kt",
            "val apiKey = \"Zx9Kq2Lm7Pw4Rt8Yb3Nc6Vd1\"",
        )

        val hit = scanner.scan(file).firstOrNull { it.ruleId == "secret.generic_assignment" }

        assertNotNull("a random-looking assigned value is worth a review", hit)
        assertEquals(Severity.MEDIUM, hit!!.severity)
        assertEquals(Confidence.LIKELY, hit.confidence)
    }

    @Test
    fun `low entropy assignment is ignored`() {
        val file = SourceFile("Api.kt", """val apiKey = "abcdefghijklmnop"""")
        val hits = scanner.scan(file).filter { it.ruleId.startsWith("secret.generic") }
        assertTrue("a plain word is not a credential", hits.isEmpty())
    }

    @Test
    fun `private key blocks are critical and are not echoed`() {
        val file = SourceFile(
            "signing/upload.pem",
            """
            -----BEGIN RSA PRIVATE KEY-----
            MIIEowIBAAKCAQEA1234567890abcdef
            -----END RSA PRIVATE KEY-----
            """.trimIndent(),
        )

        val hit = scanner.scan(file).first { it.ruleId == "secret.private_key_block" }
        assertEquals(Severity.CRITICAL, hit.severity)
        assertFalse(hit.evidence.contains("MIIEowIBAAKCAQEA"))
    }

    @Test
    fun `the scanner reports what it sees and leaves path policy to the engine`() {
        val token = "ghp_" + "Q1w2E3r4T5y6U7i8O9p0A1s2D3f4G5h6J7k8"
        val file = SourceFile("app/src/test/java/com/example/Fixture.kt", """val token = "$token"""")

        val hit = scanner.scan(file).first { it.ruleId == "secret.github_token" }

        assertEquals("a provider token shape is critical wherever it sits", Severity.CRITICAL, hit.severity)
        assertEquals(Confidence.CONFIRMED, hit.confidence)
    }

    @Test
    fun `lock files skip the generic rules but keep provider rules`() {
        val lock = SourceFile(
            "package-lock.json",
            """
            { "integrity": "sha512-abcdefghijklmnop", "token": "Zx9Kq2Lm7Pw4Rt8Yb3Nc6Vd1" }
            """.trimIndent(),
        )

        val generic = scanner.scan(lock).filter { it.ruleId.startsWith("secret.generic") }
        assertTrue("lock files are hashes, not credentials", generic.isEmpty())
    }

    @Test
    fun `entropy separates random keys from words`() {
        assertTrue(SecretScanner.shannonEntropy("Zx9Kq2Lm7Pw4Rt8Y") > 3.5)
        assertTrue(SecretScanner.shannonEntropy("aaaaaaaaaaaaaaaa") < 0.5)
        assertEquals(0.0, SecretScanner.shannonEntropy(""), 0.0)
    }

    @Test
    fun `redaction keeps a provider prefix and hides everything else`() {
        val redacted = SecretScanner.redact("AKIAIOSFODNN7EXAMPLE")
        assertTrue(redacted.startsWith("AKIA"))
        assertFalse(redacted.contains("IOSFODNN7EXAMPLE"))
    }

    @Test
    fun `a clean file produces no findings`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Clean.kt",
            """
            package com.example
            class Clean(private val keyProvider: () -> String) {
                fun use() = keyProvider()
            }
            """.trimIndent(),
        )

        assertNull(scanner.scan(file).firstOrNull())
    }
}
