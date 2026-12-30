package com.aether.app.engineeringlab.security

/** Distinguishes a provider-issued credential shape from a generic `key = "value"` assignment. */
enum class SecretKind { PROVIDER, GENERIC }

/**
 * One detection rule. [group] is the capture group that holds the credential itself; when a rule
 * has no group the whole match is the credential.
 *
 * [minEntropy] guards the rules whose shape alone is weak (a generic `sk-...` string can be a
 * placeholder). Shannon entropy over the value is a cheap way to separate a random key from prose.
 */
data class SecretRule(
    val id: String,
    val title: String,
    val severity: Severity,
    val pattern: Regex,
    val remediation: String,
    val group: Int = 0,
    val minEntropy: Double = 0.0,
    val kind: SecretKind = SecretKind.PROVIDER,
    val options: Set<RegexOption> = emptySet(),
)

/**
 * The built-in rule set.
 *
 * Every pattern is a published, provider-specific credential shape where one exists, because
 * shape-based rules keep false positives low: a rule that fires on "anything that looks random"
 * makes a report the user learns to ignore. The one generic rule that does guess
 * (`secret.generic_assignment`) is tagged [SecretKind.GENERIC] and reported at Medium with
 * [Confidence.REVIEW] unless the value passes an entropy check.
 */
object SecretRules {

    private const val ROTATE = "Rotate this credential in the provider's console, remove it from the file, and load it at runtime from the app's encrypted key store or a CI secret."

    val all: List<SecretRule> = listOf(
        SecretRule(
            id = "secret.private_key_block",
            title = "Private key block committed in source",
            severity = Severity.CRITICAL,
            pattern = Regex("""-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----"""),
            remediation = "Remove the key file from the project, rotate the key pair, and keep the private half outside the repository (CI secret or device key store).",
        ),
        SecretRule(
            id = "secret.aws_access_key_id",
            title = "AWS access key ID",
            severity = Severity.CRITICAL,
            pattern = Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.aws_secret_access_key",
            title = "AWS secret access key",
            severity = Severity.CRITICAL,
            pattern = Regex("""(?i)aws_?secret_?access_?key\s*[:=]\s*["']?([A-Za-z0-9/+=]{40})["']?"""),
            remediation = ROTATE,
            group = 1,
        ),
        SecretRule(
            id = "secret.github_token",
            title = "GitHub token",
            severity = Severity.CRITICAL,
            pattern = Regex("""\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{22,})\b"""),
            remediation = "Revoke the token on GitHub (Settings, Developer settings, Personal access tokens) and issue a new one only where it is needed.",
        ),
        SecretRule(
            id = "secret.google_api_key",
            title = "Google API key",
            severity = Severity.HIGH,
            pattern = Regex("""\bAIza[0-9A-Za-z_\-]{35}\b"""),
            remediation = "Restrict the key in Google Cloud (API and application restrictions), then move it out of source.",
        ),
        SecretRule(
            id = "secret.google_oauth_client_secret",
            title = "Google OAuth client secret",
            severity = Severity.HIGH,
            pattern = Regex("""\bGOCSPX-[A-Za-z0-9_\-]{20,}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.slack_token",
            title = "Slack token",
            severity = Severity.HIGH,
            pattern = Regex("""\bxox[abposr]-[A-Za-z0-9\-]{10,}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.slack_webhook",
            title = "Slack incoming webhook URL",
            severity = Severity.HIGH,
            pattern = Regex("""https://hooks\.slack\.com/services/[A-Za-z0-9/]{20,}"""),
            remediation = "Revoke the webhook in the Slack app settings and store the new URL outside the repository.",
        ),
        SecretRule(
            id = "secret.stripe_live_key",
            title = "Stripe live secret key",
            severity = Severity.CRITICAL,
            pattern = Regex("""\b(?:sk|rk)_live_[0-9a-zA-Z]{20,}\b"""),
            remediation = "Roll the key in the Stripe dashboard immediately; a live key in source can move real money.",
        ),
        SecretRule(
            id = "secret.openai_key",
            title = "OpenAI-style API key",
            severity = Severity.HIGH,
            pattern = Regex("""\bsk-(?:proj-|svcacct-)?[A-Za-z0-9_\-]{20,}\b"""),
            remediation = ROTATE,
            minEntropy = 3.2,
        ),
        SecretRule(
            id = "secret.anthropic_key",
            title = "Anthropic API key",
            severity = Severity.HIGH,
            pattern = Regex("""\bsk-ant-[A-Za-z0-9_\-]{20,}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.telegram_bot_token",
            title = "Telegram bot token",
            severity = Severity.HIGH,
            pattern = Regex("""\b\d{8,10}:AA[A-Za-z0-9_\-]{30,}\b"""),
            remediation = "Revoke the token with BotFather (/revoke) and load the new one from secure storage.",
        ),
        SecretRule(
            id = "secret.sendgrid_key",
            title = "SendGrid API key",
            severity = Severity.HIGH,
            pattern = Regex("""\bSG\.[A-Za-z0-9_\-]{22}\.[A-Za-z0-9_\-]{43}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.npm_token",
            title = "npm access token",
            severity = Severity.HIGH,
            pattern = Regex("""\bnpm_[A-Za-z0-9]{36}\b"""),
            remediation = "Revoke the token on npmjs.com and use an environment variable in CI.",
        ),
        SecretRule(
            id = "secret.huggingface_token",
            title = "Hugging Face token",
            severity = Severity.HIGH,
            pattern = Regex("""\bhf_[A-Za-z0-9]{30,}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.digitalocean_token",
            title = "DigitalOcean personal access token",
            severity = Severity.HIGH,
            pattern = Regex("""\bdop_v1_[a-f0-9]{64}\b"""),
            remediation = ROTATE,
        ),
        SecretRule(
            id = "secret.jwt",
            title = "JSON Web Token in source",
            severity = Severity.MEDIUM,
            pattern = Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}"""),
            remediation = "Treat a committed JWT as leaked: let it expire or revoke the session, and issue tokens at runtime.",
            minEntropy = 3.0,
        ),
        SecretRule(
            id = "secret.firebase_database_url",
            title = "Firebase Realtime Database URL",
            severity = Severity.LOW,
            pattern = Regex("""https://[a-z0-9\-]+\.firebaseio\.com"""),
            remediation = "This URL is not a secret by itself, but confirm the database rules deny public read/write.",
        ),
        SecretRule(
            id = "secret.generic_assignment",
            title = "Hardcoded credential assignment",
            severity = Severity.MEDIUM,
            pattern = Regex(
                """(?i)\b(api[_-]?key|secret|token|passwd|password|pwd|client[_-]?secret|access[_-]?key|auth[_-]?token|private[_-]?key)\b\s*[:=]\s*["']([^"'\n]{8,})["']""",
            ),
            remediation = "Move the value into encrypted storage or a build-time secret and keep only a placeholder in source.",
            group = 2,
            minEntropy = 3.0,
            kind = SecretKind.GENERIC,
        ),
        SecretRule(
            id = "secret.generic_property",
            title = "Credential in a properties or env file",
            severity = Severity.MEDIUM,
            pattern = Regex(
                """(?i)^\s*(api[_-]?key|secret|token|password|passwd|client[_-]?secret|access[_-]?key)\s*[:=]\s*([A-Za-z0-9_\-+/=.]{12,})\s*$""",
                setOf(RegexOption.MULTILINE),
            ),
            remediation = "Keep secrets out of checked-in properties files; supply them from CI secrets or the device key store.",
            group = 2,
            minEntropy = 3.0,
            kind = SecretKind.GENERIC,
            options = setOf(RegexOption.MULTILINE),
        ),
    )

    /** Lock files and generated bundles hold hashes, not credentials; the generic rules skip them. */
    val generatedFileSuffixes = listOf(
        "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "poetry.lock", "Cargo.lock",
        "gradle.lockfile", ".min.js", ".min.css", ".map",
    )
}
