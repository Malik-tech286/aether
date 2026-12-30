package com.aether.app.engineeringlab.security

/**
 * Audits WebView configuration in Kotlin and Java sources.
 *
 * The checks follow the combinations that actually turn a WebView into a hole: JavaScript enabled
 * together with a Java bridge, file-URL access combined with universal access, mixed content
 * allowed, and a client that proceeds past an SSL error. Each finding names the file and line so
 * the fix is a jump away.
 */
class WebViewAudit {

    private data class Rule(
        val id: String,
        val title: String,
        val severity: Severity,
        val pattern: Regex,
        val remediation: String,
        val confidence: Confidence = Confidence.CONFIRMED,
    )

    private val rules = listOf(
        Rule(
            id = "webview.javascript_interface",
            title = "JavaScript bridge exposed to page content",
            severity = Severity.HIGH,
            pattern = Regex("""\.addJavascriptInterface\s*\("""),
            remediation = "Drop addJavascriptInterface. If the page must call into the app, use WebViewCompat.addWebMessageListener with a trusted origin list, and only expose methods that validate their input.",
        ),
        Rule(
            id = "webview.file_url_access",
            title = "File-URL access enabled in WebView",
            severity = Severity.HIGH,
            pattern = Regex("""setAllow(?:Universal)?AccessFromFileURLs\s*\(\s*true\s*\)|allow(?:Universal)?AccessFromFileURLs\s*=\s*true"""),
            remediation = "Leave allowFileAccessFromFileURLs and allowUniversalAccessFromFileURLs false. Load local content through WebViewAssetLoader instead of file:// URLs.",
        ),
        Rule(
            id = "webview.file_access",
            title = "WebView file access enabled",
            severity = Severity.MEDIUM,
            pattern = Regex("""setAllowFileAccess\s*\(\s*true\s*\)|allowFileAccess\s*=\s*true"""),
            remediation = "Disable file access unless the app renders its own local assets, and serve those through WebViewAssetLoader.",
        ),
        Rule(
            id = "webview.content_access",
            title = "WebView content-provider access enabled",
            severity = Severity.LOW,
            pattern = Regex("""setAllowContentAccess\s*\(\s*true\s*\)|allowContentAccess\s*=\s*true"""),
            remediation = "Disable content access unless the page must open content:// URIs.",
        ),
        Rule(
            id = "webview.mixed_content_always",
            title = "Mixed content allowed in WebView",
            severity = Severity.HIGH,
            pattern = Regex("""MIXED_CONTENT_ALWAYS_ALLOW"""),
            remediation = "Use MIXED_CONTENT_NEVER_ALLOW. Allowing HTTP subresources on an HTTPS page defeats transport security.",
        ),
        Rule(
            id = "webview.ssl_error_proceed",
            title = "WebView continues past an SSL error",
            severity = Severity.CRITICAL,
            pattern = Regex("""onReceivedSslError[\s\S]{0,200}?\.proceed\s*\(\s*\)"""),
            remediation = "Call handler.cancel() on every SSL error. Proceeding turns a certificate warning into an accepted man-in-the-middle.",
        ),
        Rule(
            id = "webview.save_password",
            title = "WebView password saving enabled",
            severity = Severity.MEDIUM,
            pattern = Regex("""setSavePassword\s*\(\s*true\s*\)|savePassword\s*=\s*true"""),
            remediation = "Leave password saving off; use the platform autofill or the app's own encrypted store.",
        ),
        Rule(
            id = "webview.safe_browsing_disabled",
            title = "Safe Browsing disabled",
            severity = Severity.MEDIUM,
            pattern = Regex("""setSafeBrowsingEnabled\s*\(\s*false\s*\)|safeBrowsingEnabled\s*=\s*false"""),
            remediation = "Keep Safe Browsing enabled; it is the only built-in defence against known malicious pages.",
        ),
        Rule(
            id = "webview.javascript_enabled",
            title = "JavaScript enabled in WebView",
            severity = Severity.MEDIUM,
            pattern = Regex("""setJavaScriptEnabled\s*\(\s*true\s*\)|javaScriptEnabled\s*=\s*true"""),
            remediation = "Keep JavaScript disabled unless the page needs it, and if it does, load only app-owned or allow-listed HTTPS origins.",
        ),
        Rule(
            id = "webview.dom_storage",
            title = "WebView DOM storage enabled",
            severity = Severity.INFORMATIONAL,
            pattern = Regex("""setDomStorageEnabled\s*\(\s*true\s*\)|domStorageEnabled\s*=\s*true"""),
            remediation = "Expected for most web apps; confirm nothing sensitive is kept in localStorage, which is not encrypted.",
        ),
        Rule(
            id = "webview.universal_access_unknown_origin",
            title = "WebView loads remote content",
            severity = Severity.LOW,
            pattern = Regex("""loadUrl\s*\(\s*["']https?://"""),
            remediation = "Confirm the loaded origin is one the app controls or explicitly trusts, and restrict navigation with shouldOverrideUrlLoading.",
            confidence = Confidence.REVIEW,
        ),
    )

    fun scan(file: SourceFile): List<Finding> {
        if (file.text.isEmpty()) return emptyList()
        if (!file.path.endsWith(".kt") && !file.path.endsWith(".java")) return emptyList()
        if (!file.text.contains("WebView") && !file.text.contains("WebSettings")) return emptyList()
        val lineStarts = TextPositions.lineStarts(file.text)
        val findings = ArrayList<Finding>()
        for (rule in rules) {
            for (match in rule.pattern.findAll(file.text)) {
                findings += Finding(
                    ruleId = rule.id,
                    title = rule.title,
                    severity = rule.severity,
                    category = SecurityCategory.WEBVIEW,
                    file = file.path,
                    line = TextPositions.lineFromStarts(lineStarts, match.range.first),
                    evidence = TextPositions.lineTextAt(file.text, match.range.first),
                    remediation = rule.remediation,
                    confidence = rule.confidence,
                )
            }
        }
        return findings
    }
}
