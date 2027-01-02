package com.aether.app.engineeringlab.security

import java.security.MessageDigest

/**
 * Finds credentials in project files.
 *
 * Two things make this usable rather than noisy:
 *  - placeholders are filtered before a rule can fire, because `apiKey = "YOUR_KEY_HERE"` is a
 *    template, not a leak;
 *  - the value is never copied into a [Finding]. The evidence line keeps the surrounding text but
 *    the credential is replaced by its length and a short fingerprint, so an exported report can
 *    be shared without leaking the secret it reports.
 */
class SecretScanner(
    private val rules: List<SecretRule> = SecretRules.all,
    private val minEntropy: Double = 3.0,
) {

    fun scan(file: SourceFile): List<Finding> {
        if (file.text.isEmpty()) return emptyList()
        val lineStarts = TextPositions.lineStarts(file.text)
        val findings = ArrayList<Finding>()
        for (rule in rules) {
            if (rule.kind == SecretKind.GENERIC && isGeneratedFile(file.path)) continue
            for (match in rule.pattern.findAll(file.text)) {
                val value = match.groups[rule.group]?.value
                    ?: if (rule.group == 0) match.value else continue
                if (value.isEmpty()) continue
                if (rule.kind == SecretKind.GENERIC) {
                    if (isPlaceholder(value)) continue
                    if (shannonEntropy(value) < rule.minEntropy) continue
                } else if (rule.minEntropy > 0.0 && shannonEntropy(value) < rule.minEntropy) {
                    continue
                }
                if (isPlaceholder(value)) continue
                val line = TextPositions.lineFromStarts(lineStarts, match.range.first)
                findings += Finding(
                    ruleId = rule.id,
                    title = rule.title,
                    severity = rule.severity,
                    category = SecurityCategory.SECRETS,
                    file = file.path,
                    line = line,
                    evidence = evidenceFor(file.text, match.range.first, value),
                    remediation = rule.remediation,
                    confidence = confidenceFor(rule, value),
                )
            }
        }
        return findings
    }

    private fun confidenceFor(rule: SecretRule, value: String): Confidence = when {
        rule.kind == SecretKind.PROVIDER -> Confidence.CONFIRMED
        shannonEntropy(value) >= 3.6 -> Confidence.LIKELY
        else -> Confidence.REVIEW
    }

    private fun isGeneratedFile(path: String): Boolean {
        val lower = path.lowercase()
        return SecretRules.generatedFileSuffixes.any { lower.endsWith(it.lowercase()) }
    }

    /**
     * Evidence is the source line with the credential masked. Keeping the surrounding text (the
     * variable name, the quotes) tells the user what to fix without printing the secret.
     */
    private fun evidenceFor(text: String, offset: Int, value: String): String {
        val line = TextPositions.lineTextAt(text, offset)
        val masked = redact(value)
        if (line.isEmpty()) return masked
        return if (line.contains(value)) line.replace(value, masked) else line
    }

    companion object {

        private val providerPrefixes = listOf(
            "github_pat_", "ghp_", "gho_", "ghu_", "ghs_", "ghr_", "AKIA", "ASIA", "AIza", "GOCSPX-",
            "xoxb-", "xoxp-", "xoxa-", "xoxs-", "xoxr-", "sk_live_", "rk_live_", "sk-ant-", "sk-proj-",
            "npm_", "hf_", "dop_v1_", "SG.",
        )

        private val placeholderValues = setOf(
            "password", "passwd", "pwd", "secret", "token", "apikey", "api_key", "apikeyhere",
            "changeme", "change_me", "change-me", "yourkey", "your_key", "yourtoken", "your_secret",
            "example", "example_key", "test", "testing", "dummy", "placeholder", "todo", "none",
            "null", "undefined", "redacted", "xxxxxxxx", "12345678", "1234567890", "hunter2",
            "keystore_password", "storepassword", "keypassword", "notarealkey",
        )

        /**
         * True when the value cannot be a live credential. Templates, references to runtime
         * sources and obvious filler are all excluded here rather than by a per-rule regex.
         */
        fun isPlaceholder(value: String): Boolean {
            val trimmed = value.trim().trim('"', '\'', ' ', '\t')
            if (trimmed.isEmpty()) return true
            val lower = trimmed.lowercase()
            if (lower in placeholderValues) return true
            if (lower.startsWith("your_") || lower.startsWith("your-") || lower.startsWith("yourkey")) return true
            if (lower.startsWith("insert_") || lower.startsWith("replace_") || lower.startsWith("put_")) return true
            if (lower.startsWith("xxx") || lower.startsWith("***")) return true
            if (lower.contains("placeholder") || lower.contains("example") || lower.contains("dummy")) return true
            if (lower.contains("sample") || lower.contains("changeme") || lower.contains("redacted")) return true
            if (lower.contains("_here") || lower.endsWith("_here")) return true
            if (trimmed.startsWith("\$") || trimmed.contains("\${") || trimmed.contains("%s")) return true
            if (trimmed.startsWith("<") || trimmed.startsWith("{")) return true
            if (trimmed.startsWith("BuildConfig.") || trimmed.startsWith("R.")) return true
            if (trimmed.contains("getenv(") || trimmed.startsWith("process.env") || trimmed.startsWith("System.")) return true
            if (trimmed.all { it == trimmed.first() }) return true
            if (trimmed.count { it == '*' } >= trimmed.length / 2) return true
            if (trimmed.length < 8) return true
            if (isSequentialRun(trimmed)) return true
            return false
        }

        /**
         * `abcdefghijklmnop` and `1234567890` are filler, not credentials, but they carry high
         * character entropy. A monotonic run is the one shape entropy cannot separate, so it is
         * filtered explicitly.
         */
        fun isSequentialRun(value: String): Boolean {
            if (value.length < 4) return false
            var ascending = true
            var descending = true
            for (index in 1 until value.length) {
                val step = value[index].code - value[index - 1].code
                if (step != 1) ascending = false
                if (step != -1) descending = false
                if (!ascending && !descending) return false
            }
            return ascending || descending
        }

        /** Shannon entropy per character. Random keys sit near 4; English words near 2.5. */
        fun shannonEntropy(value: String): Double {
            if (value.isEmpty()) return 0.0
            val counts = HashMap<Char, Int>(value.length)
            for (char in value) counts[char] = (counts[char] ?: 0) + 1
            var entropy = 0.0
            for (count in counts.values) {
                val probability = count.toDouble() / value.length
                entropy -= probability * (Math.log(probability) / Math.log(2.0))
            }
            return entropy
        }

        /**
         * Never returns the secret. A recognised provider prefix stays so the user can tell which
         * credential to rotate; everything after it is replaced.
         */
        fun redact(value: String): String {
            val trimmed = value.trim()
            val prefix = providerPrefixes.firstOrNull { trimmed.startsWith(it) } ?: ""
            val fingerprint = fingerprint(trimmed)
            return "${prefix}•••••••• (${trimmed.length} chars, sha256:$fingerprint)"
        }

        fun fingerprint(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return digest.take(4).joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
