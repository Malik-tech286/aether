package com.aether.app.engineeringlab.security

/**
 * Reads AndroidManifest.xml and reports the parts that decide the app's attack surface.
 *
 * It parses the manifest with a small tag scanner rather than a DOM parser on purpose: the scan
 * must run on the device over files from any workspace (including an SSH host), it must not pull a
 * parser dependency into the app, and it must keep exact line numbers. Manifests are flat, and the
 * scanner tracks nesting so an `<intent-filter>` is attributed to the component that contains it.
 */
class ManifestAnalyzer(private val permissions: PermissionCatalog = PermissionCatalog) {

    private data class Component(
        val tag: String,
        val name: String,
        val exported: Boolean?,
        val permission: String?,
        val grantUriPermissions: Boolean,
        val line: Int,
        var hasIntentFilter: Boolean = false,
        val actions: MutableList<String> = mutableListOf(),
    )

    fun analyze(path: String, text: String): List<Finding> {
        if (text.isBlank()) return emptyList()
        val findings = ArrayList<Finding>()
        val lineStarts = TextPositions.lineStarts(text)
        val tagPattern = Regex("""<(/?)([A-Za-z0-9_.:\-]+)([^>]*?)(/?)>""")
        val components = ArrayList<Component>()
        var current: Component? = null
        var sawNetworkSecurityConfig = false
        var sawCleartextAttribute = false

        for (match in tagPattern.findAll(text)) {
            val closing = match.groupValues[1] == "/"
            val tag = match.groupValues[2]
            val attributeText = match.groupValues[3]
            val selfClosing = match.groupValues[4] == "/"
            val line = TextPositions.lineFromStarts(lineStarts, match.range.first)

            if (closing) {
                if (tag in componentTags && current?.tag == tag) current = null
                continue
            }

            when (tag) {
                "application" -> {
                    val attributes = attributes(attributeText)
                    if (attributes["networkSecurityConfig"] != null) sawNetworkSecurityConfig = true
                    if (attributes.containsKey("usesCleartextTraffic")) sawCleartextAttribute = true
                    applicationFindings(path, line, attributes, findings)
                }
                "uses-permission", "uses-permission-sdk-23" -> {
                    val name = attributes(attributeText)["name"] ?: continue
                    permissionFindings(path, line, name, findings)
                }
                in componentTags -> {
                    val attributes = attributes(attributeText)
                    val component = Component(
                        tag = tag,
                        name = attributes["name"].orEmpty().ifBlank { "(unnamed $tag)" },
                        exported = boolAttr(attributes["exported"]),
                        permission = attributes["permission"],
                        grantUriPermissions = boolAttr(attributes["grantUriPermissions"]) ?: false,
                        line = line,
                    )
                    components += component
                    current = component
                }
                "intent-filter" -> current?.hasIntentFilter = true
                "action" -> attributes(attributeText)["name"]?.let { action -> current?.actions?.add(action) }
            }
            if (selfClosing) continue
        }

        components.forEach { componentFindings(path, it, findings) }

        if (!sawNetworkSecurityConfig && !sawCleartextAttribute) {
            findings += Finding(
                ruleId = "manifest.no_network_security_config",
                title = "No networkSecurityConfig declared",
                severity = Severity.INFORMATIONAL,
                category = SecurityCategory.MANIFEST,
                file = path,
                line = 1,
                evidence = "<application> has neither android:networkSecurityConfig nor android:usesCleartextTraffic",
                remediation = "Declare a network security config so cleartext policy and trust anchors are explicit rather than default.",
                confidence = Confidence.CONFIRMED,
            )
        }
        return findings
    }

    private fun applicationFindings(
        path: String,
        line: Int,
        attributes: Map<String, String>,
        findings: MutableList<Finding>,
    ) {
        if (boolAttr(attributes["debuggable"]) == true) {
            findings += Finding(
                ruleId = "manifest.debuggable",
                title = "Application is debuggable",
                severity = Severity.CRITICAL,
                category = SecurityCategory.MANIFEST,
                file = path,
                line = line,
                evidence = "android:debuggable=\"true\"",
                remediation = "Remove android:debuggable from the release manifest. A debuggable release lets anyone attach a debugger and read app memory.",
                confidence = Confidence.CONFIRMED,
            )
        }
        if (boolAttr(attributes["usesCleartextTraffic"]) == true) {
            findings += Finding(
                ruleId = "manifest.cleartext_traffic",
                title = "Cleartext HTTP allowed by the manifest",
                severity = Severity.HIGH,
                category = SecurityCategory.NETWORK,
                file = path,
                line = line,
                evidence = "android:usesCleartextTraffic=\"true\"",
                remediation = "Set android:usesCleartextTraffic=\"false\" and use a network security config that pins the domains, if any, that still need HTTP.",
                confidence = Confidence.CONFIRMED,
            )
        }
        when (boolAttr(attributes["allowBackup"])) {
            true -> findings += Finding(
                ruleId = "manifest.allow_backup",
                title = "Application data included in device backups",
                severity = Severity.LOW,
                category = SecurityCategory.MANIFEST,
                file = path,
                line = line,
                evidence = "android:allowBackup=\"true\"",
                remediation = "If the app stores credentials or chat history, set allowBackup=\"false\" or exclude sensitive stores with android:fullBackupContent.",
                confidence = Confidence.CONFIRMED,
            )
            null -> findings += Finding(
                ruleId = "manifest.allow_backup_default",
                title = "Backup is enabled by default",
                severity = Severity.INFORMATIONAL,
                category = SecurityCategory.MANIFEST,
                file = path,
                line = line,
                evidence = "<application> does not declare android:allowBackup, which defaults to true",
                remediation = "Declare allowBackup explicitly so the choice is deliberate.",
                confidence = Confidence.CONFIRMED,
            )
            else -> Unit
        }
    }

    private fun permissionFindings(path: String, line: Int, name: String, findings: MutableList<Finding>) {
        val entry = permissions.lookup(name) ?: return
        findings += Finding(
            ruleId = "permission." + name.substringAfterLast('.'),
            title = "Sensitive permission: ${name.substringAfterLast('.')}",
            severity = entry.severity,
            category = SecurityCategory.PERMISSIONS,
            file = path,
            line = line,
            evidence = "<uses-permission android:name=\"$name\" />",
            remediation = "${entry.reason} Confirm the feature actually needs it; drop the permission if it does not.",
            confidence = Confidence.CONFIRMED,
        )
    }

    /**
     * Permissions that only the platform or a signature-matched app can hold. An exported component
     * guarded by one of these is not reachable by an ordinary third-party app, so reporting it as an
     * unguarded exported component is a false positive - the exact noise that makes a security
     * report get ignored. `MANAGE_DOCUMENTS` in particular is the standard guard for a
     * DocumentsProvider, whose whole purpose is to be exported.
     */
    private val systemHeldPermissions = setOf(
        "android.permission.MANAGE_DOCUMENTS",
        "android.permission.BIND_ACCESSIBILITY_SERVICE",
        "android.permission.BIND_DEVICE_ADMIN",
        "android.permission.BIND_JOB_SERVICE",
        "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        "android.permission.BIND_INPUT_METHOD",
        "android.permission.BIND_VPN_SERVICE",
        "android.permission.BIND_WALLPAPER",
        "android.permission.BIND_CHOOSER_TARGET_SERVICE",
        "android.permission.BIND_CARRIER_SERVICES",
        "android.permission.BIND_TELECOM_CONNECTION_SERVICE",
        "android.permission.DUMP",
        "android.permission.INSTALL_PACKAGES",
        "android.permission.READ_LOGS",
    )

    private fun isSystemHeld(permission: String?): Boolean {
        val value = permission?.trim() ?: return false
        if (value in systemHeldPermissions) return true
        // Every BIND_* permission is signature-level by definition.
        return value.substringAfterLast('.').startsWith("BIND_")
    }

    private fun componentFindings(path: String, component: Component, findings: MutableList<Finding>) {
        val label = "${component.tag} ${component.name}"
        if (component.exported == true) {
            if (component.permission == null) {
                val exposure = externalExposure(component)
                findings += Finding(
                    ruleId = "manifest.exported_without_permission",
                    title = exposure.title,
                    severity = exposure.severity,
                    category = SecurityCategory.MANIFEST,
                    file = path,
                    line = component.line,
                    evidence = "<${component.tag} android:name=\"${component.name}\" android:exported=\"true\"> with no android:permission" +
                        if (component.actions.isEmpty()) "" else " and " + component.actions.joinToString(", "),
                    remediation = exposure.remediation,
                    confidence = Confidence.CONFIRMED,
                )
            }
            if (component.tag == "provider" && component.grantUriPermissions) {
                val systemGuarded = isSystemHeld(component.permission)
                findings += Finding(
                    ruleId = "manifest.provider_uri_grants",
                    title = if (systemGuarded) "Exported provider grants URI permissions (system-guarded)" else "Exported provider grants URI permissions",
                    severity = if (systemGuarded) Severity.INFORMATIONAL else Severity.HIGH,
                    category = SecurityCategory.MANIFEST,
                    file = path,
                    line = component.line,
                    evidence = "<provider android:name=\"${component.name}\" android:grantUriPermissions=\"true\" android:permission=\"${component.permission}\">",
                    remediation = if (systemGuarded) {
                        "This is the standard pattern for a DocumentsProvider: only the system holds ${component.permission}, and URI grants are how the picker hands out access. Keep the provider's own path checks in place."
                    } else {
                        "Restrict grantUriPermissions with android:pathPermission or a <grant-uri-permission> subset; a blanket grant lets a caller read any file the provider serves."
                    },
                    confidence = Confidence.CONFIRMED,
                )
            }
        } else if (component.exported == null && component.hasIntentFilter) {
            findings += Finding(
                ruleId = "manifest.exported_not_declared",
                title = "$label has an intent filter but does not declare android:exported",
                severity = Severity.INFORMATIONAL,
                category = SecurityCategory.MANIFEST,
                file = path,
                line = component.line,
                evidence = "<${component.tag} android:name=\"${component.name}\"> with <intent-filter> and no android:exported",
                remediation = "Declare android:exported explicitly. On API 31+ an activity, service or receiver with an intent filter must state it, and the install fails without it.",
                confidence = Confidence.CONFIRMED,
            )
        }
    }

    /** Manifest booleans are "true"/"false"; accept any case and nothing else. */
    private fun boolAttr(value: String?): Boolean? = when (value?.trim()?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private data class Exposure(val title: String, val severity: Severity, val remediation: String)

    /**
     * How much an exported, unguarded component actually exposes.
     *
     * A launcher activity has to be exported; a share target and a system-bound service are exported
     * because the system calls them. Reporting those at the same severity as an arbitrary exported
     * service is how a report earns the ignore button. Anything that is exported without a reason
     * the platform requires stays High.
     */
    private fun externalExposure(component: Component): Exposure {
        val actions = component.actions
        val launcher = actions.any { it == "android.intent.action.MAIN" }
        val shareTarget = actions.any {
            it == "android.intent.action.SEND" || it == "android.intent.action.SEND_MULTIPLE"
        }
        val systemBound = actions.any {
            it == "android.speech.RecognitionService" ||
                it == "android.service.voice.VoiceInteractionService" ||
                it == "android.service.notification.NotificationListenerService" ||
                it == "android.content.action.DOCUMENTS_PROVIDER"
        }
        return when {
            launcher -> Exposure(
                "Launcher activity is exported (required)",
                Severity.INFORMATIONAL,
                "The platform requires a MAIN/LAUNCHER activity to be exported. Keep its intent filters narrow and validate any deep-link data it receives.",
            )
            shareTarget -> Exposure(
                "Share target is exported",
                Severity.LOW,
                "A share target must be exported. Validate the shared URI and MIME type before acting on them, and do not trust the sending app.",
            )
            systemBound -> Exposure(
                "System-bound component is exported",
                Severity.LOW,
                "The system binds this component by its action. Keep the implementation defensive: treat every intent and extras as untrusted input.",
            )
            else -> Exposure(
                "Exported component without a permission guard",
                Severity.HIGH,
                "Set android:exported=\"false\" unless another app must reach it. If it must, add a signature-level android:permission and validate every input.",
            )
        }
    }

    private fun attributes(text: String): Map<String, String> {
        if (text.isBlank()) return emptyMap()
        val pattern = Regex("""([A-Za-z0-9_]+:[A-Za-z0-9_]+)\s*=\s*"([^"]*)"""")
        val result = LinkedHashMap<String, String>()
        for (match in pattern.findAll(text)) {
            result[match.groupValues[1].substringAfter(':')] = match.groupValues[2]
        }
        return result
    }

    private companion object {
        val componentTags = setOf("activity", "activity-alias", "service", "receiver", "provider")
    }
}
