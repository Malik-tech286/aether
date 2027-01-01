package com.aether.app.engineeringlab.security

/**
 * Audits HTTP/HTTPS usage in Kotlin and Java sources: plaintext endpoints, trust-all managers and
 * hostname verifiers that accept anything.
 *
 * XML namespace URLs (`http://schemas.android.com/...`) and loopback addresses are skipped: they
 * are never fetched over the network, and reporting them would bury the real cleartext endpoints.
 */
class NetworkAudit {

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
            id = "network.trust_all_certificates",
            title = "TLS certificate validation bypassed",
            severity = Severity.CRITICAL,
            pattern = Regex("""checkServerTrusted\s*\([^)]*\)[^{;]{0,120}\{\s*\}"""),
            remediation = "Delete the empty checkServerTrusted override. It accepts any certificate, which removes the only protection against interception.",
        ),
        Rule(
            id = "network.hostname_verifier_accept_all",
            title = "Hostname verification accepts any host",
            severity = Severity.CRITICAL,
            pattern = Regex(
                """ALLOW_ALL_HOSTNAME_VERIFIER""" +
                    """|hostnameVerifier\s*[=(]?\s*(?:HostnameVerifier\s*)?\{\s*_\s*,\s*_\s*->\s*true""" +
                    """|hostnameVerifier\s*=\s*HostnameVerifier\s*\{[^}]{0,80}return\s+true""" +
                    """|override\s+fun\s+verify\s*\([^)]*\)[^{;]{0,40}\{?\s*return\s+true""" +
                    """|fun\s+verify\s*\([^)]*host[^)]*\)[^{;]{0,40}\{?\s*return\s+true""",
            ),
            remediation = "Use the platform default hostname verifier. Accepting any host lets a certificate for another domain pass as the real server.",
        ),
        Rule(
            id = "network.custom_trust_manager",
            title = "Custom X509TrustManager installed",
            severity = Severity.MEDIUM,
            pattern = Regex("""X509TrustManager\s*\{|sslSocketFactory\s*\("""),
            remediation = "Verify the custom trust manager pins a known certificate instead of trusting the system store blindly, and that it is only used for pinned hosts.",
            confidence = Confidence.REVIEW,
        ),
        Rule(
            id = "network.cleartext_url",
            title = "Cleartext HTTP endpoint",
            severity = Severity.MEDIUM,
            pattern = Regex("""["']http://([A-Za-z0-9.\-]+)"""),
            remediation = "Use https:// for this endpoint. Traffic over http:// can be read and modified on any shared network.",
        ),
        Rule(
            id = "network.cleartext_socket",
            title = "Cleartext socket or URLConnection",
            severity = Severity.MEDIUM,
            pattern = Regex("""URL\s*\(\s*["']http://|Socket\s*\(\s*["'][A-Za-z0-9.\-]+["']\s*,"""),
            remediation = "Wrap the connection in TLS, or move to HTTPS with a pinned host.",
        ),
        Rule(
            id = "network.ssl_disable_verification",
            title = "SSL verification explicitly disabled",
            severity = Severity.CRITICAL,
            // setSSLSocketFactory is covered by the custom trust manager rule below; matching it here
            // too produced two findings for one line.
            pattern = Regex("""setDefaultHostnameVerifier|TrustAllCerts|NoopHostnameVerifier"""),
            remediation = "Remove the global override. A process-wide trust-all setting affects every HTTPS call the app makes, not just the one being debugged.",
        ),
    )

    /** Hosts that appear in `http://` URLs but are XML namespaces or loopback, never requests. */
    private val allowedHttpHosts = listOf(
        "schemas.android.com", "www.w3.org", "w3.org", "xmlpull.org", "ns.adobe.com",
        "apache.org", "xml.org", "purl.org", "localhost", "127.0.0.1", "10.0.2.2", "0.0.0.0",
        "schemas.xmlsoap.org", "java.sun.com", "json-schema.org", "openxmlformats.org",
    )

    fun scan(file: SourceFile): List<Finding> {
        if (file.text.isEmpty()) return emptyList()
        if (!file.path.endsWith(".kt") && !file.path.endsWith(".java")) return emptyList()
        val lineStarts = TextPositions.lineStarts(file.text)
        val findings = ArrayList<Finding>()
        for (rule in rules) {
            for (match in rule.pattern.findAll(file.text)) {
                val line = TextPositions.lineFromStarts(lineStarts, match.range.first)
                if (rule.id == "network.cleartext_url" || rule.id == "network.cleartext_socket") {
                    if (isCommentLine(file.text, match.range.first)) continue
                    val host = cleartextHost(match.value)
                    if (host != null && allowedHttpHosts.any { host == it || host.endsWith(".$it") }) continue
                }
                findings += Finding(
                    ruleId = rule.id,
                    title = rule.title,
                    severity = rule.severity,
                    category = SecurityCategory.NETWORK,
                    file = file.path,
                    line = line,
                    evidence = TextPositions.lineTextAt(file.text, match.range.first),
                    remediation = rule.remediation,
                    confidence = rule.confidence,
                )
            }
        }
        return findings
    }

    private fun cleartextHost(matched: String): String? {
        val index = matched.indexOf("http://")
        if (index < 0) return null
        return matched.substring(index + 7).takeWhile { it.isLetterOrDigit() || it == '.' || it == '-' }.ifBlank { null }
    }

    private fun isCommentLine(text: String, offset: Int): Boolean {
        val line = TextPositions.lineTextAt(text, offset)
        val trimmed = line.trimStart()
        return trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
    }
}
