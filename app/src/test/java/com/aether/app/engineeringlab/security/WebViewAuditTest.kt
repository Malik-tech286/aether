package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewAuditTest {

    private val audit = WebViewAudit()

    @Test
    fun `javascript bridge is high severity`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Web.kt",
            """
            val webView = WebView(context)
            webView.addJavascriptInterface(bridge, "Aether")
            """.trimIndent(),
        )

        val hit = audit.scan(file).first { it.ruleId == "webview.javascript_interface" }
        assertEquals(Severity.HIGH, hit.severity)
        assertEquals(SecurityCategory.WEBVIEW, hit.category)
        assertEquals(2, hit.line)
    }

    @Test
    fun `kotlin property style settings are detected`() {
        val file = SourceFile(
            "Web.kt",
            """
            val webView = WebView(context)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.settings.allowUniversalAccessFromFileURLs = true
            """.trimIndent(),
        )

        val ids = audit.scan(file).map { it.ruleId }.toSet()
        assertTrue(ids.contains("webview.javascript_enabled"))
        assertTrue(ids.contains("webview.file_access"))
        assertTrue(ids.contains("webview.file_url_access"))
    }

    @Test
    fun `proceeding past an ssl error is critical`() {
        val file = SourceFile(
            "Web.kt",
            """
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }
            """.trimIndent(),
        )

        val hit = audit.scan(file).first { it.ruleId == "webview.ssl_error_proceed" }
        assertEquals(Severity.CRITICAL, hit.severity)
    }

    @Test
    fun `mixed content always allow is high`() {
        val file = SourceFile(
            "Web.kt",
            "webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW",
        )
        val hit = audit.scan(file).first { it.ruleId == "webview.mixed_content_always" }
        assertEquals(Severity.HIGH, hit.severity)
    }

    @Test
    fun `safe defaults produce no findings`() {
        val file = SourceFile(
            "Web.kt",
            """
            val webView = WebView(context)
            webView.settings.javaScriptEnabled = false
            webView.settings.allowFileAccess = false
            webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            """.trimIndent(),
        )

        val findings = audit.scan(file)
        assertTrue("a hardened WebView is silent: ${findings.map { it.ruleId }}", findings.isEmpty())
    }

    @Test
    fun `files without a WebView are skipped`() {
        val file = SourceFile("app/src/main/java/com/example/Plain.kt", "class Plain")
        assertTrue(audit.scan(file).isEmpty())
    }

    @Test
    fun `java sources are scanned too`() {
        val file = SourceFile(
            "app/src/main/java/com/example/Web.java",
            """
            WebView view = new WebView(context);
            view.getSettings().setJavaScriptEnabled(true);
            """.trimIndent(),
        )
        assertTrue(audit.scan(file).any { it.ruleId == "webview.javascript_enabled" })
    }
}
