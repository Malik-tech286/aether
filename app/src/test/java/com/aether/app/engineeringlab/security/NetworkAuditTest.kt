package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkAuditTest {

    private val audit = NetworkAudit()

    @Test
    fun `cleartext endpoint is a medium network finding`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Api.kt",
            """private const val BASE = "http://api.aether.example/v1"""",
        )

        val hit = audit.scan(file).first { it.ruleId == "network.cleartext_url" }
        assertEquals(Severity.MEDIUM, hit.severity)
        assertEquals(SecurityCategory.NETWORK, hit.category)
    }

    @Test
    fun `xml namespace hosts are not cleartext endpoints`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Ns.kt",
            """val ns = "http://schemas.android.com/apk/res/android"""",
        )

        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `loopback endpoints are allowed`() {
        val file = SourceFile("Api.kt", """val local = "http://127.0.0.1:8080/health"""")
        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `a commented out http url is not a finding`() {
        val file = SourceFile(
            "Api.kt",
            """
            // old endpoint: "http://legacy.aether.example/v1"
            val current = "https://api.aether.example/v1"
            """.trimIndent(),
        )

        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `empty checkServerTrusted is critical`() {
        val file = SourceFile(
            "Tls.kt",
            """
            object TrustAll : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            }
            """.trimIndent(),
        )

        val hit = audit.scan(file).first { it.ruleId == "network.trust_all_certificates" }
        assertEquals(Severity.CRITICAL, hit.severity)
    }

    @Test
    fun `accept-all hostname verifier is critical`() {
        val file = SourceFile(
            "Tls.kt",
            "builder.hostnameVerifier { _, _ -> true }",
        )

        val findings = audit.scan(file)
        assertTrue(findings.any { it.ruleId == "network.hostname_verifier_accept_all" })
    }

    @Test
    fun `https only code is silent`() {
        val file = SourceFile(
            "Api.kt",
            """val base = "https://api.aether.example/v1"""",
        )
        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `an ssl socket factory is reported once, not twice`() {
        val file = SourceFile(
            "Tls.kt",
            "builder.sslSocketFactory(factory, trustManager)",
        )
        val findings = audit.scan(file)
        assertEquals("one line must not produce two findings", 1, findings.size)
        assertEquals("network.custom_trust_manager", findings.first().ruleId)
    }

    @Test
    fun `non source files are skipped`() {
        val file = SourceFile("docs/notes.md", "http://api.aether.example")
        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `evidence keeps the line and never hides the location`() {
        val file = SourceFile("Api.kt", "\n\nval base = \"http://api.aether.example/v1\"")
        val hit = audit.scan(file).first { it.ruleId == "network.cleartext_url" }
        assertEquals(3, hit.line)
        assertFalse(hit.evidence.isBlank())
        assertEquals("Api.kt:3", hit.location)
    }
}
