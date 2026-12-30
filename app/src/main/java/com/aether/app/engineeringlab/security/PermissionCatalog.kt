package com.aether.app.engineeringlab.security

/**
 * Android permissions that grant access to user data or to behaviour an attacker can abuse.
 *
 * The list is deliberately not "all permissions": flagging INTERNET or VIBRATE teaches the user
 * to ignore the report. Each entry carries the severity its grant deserves and a one-line reason,
 * which is what the manifest finding shows instead of a generic warning.
 */
object PermissionCatalog {

    data class DangerousPermission(val name: String, val severity: Severity, val reason: String)

    private val byName: Map<String, DangerousPermission> = buildMap {
        fun add(severity: Severity, reason: String, vararg names: String) {
            names.forEach { put(it, DangerousPermission(it, severity, reason)) }
        }

        add(
            Severity.HIGH,
            "Full filesystem access outside the app sandbox; Google Play requires a declared core use.",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
        )
        add(
            Severity.HIGH,
            "Draws over other apps, which is the classic tapjacking and overlay-attack vector.",
            "android.permission.SYSTEM_ALERT_WINDOW",
        )
        add(
            Severity.HIGH,
            "Can install packages, so a compromised build can side-load anything.",
            "android.permission.REQUEST_INSTALL_PACKAGES",
        )
        add(
            Severity.HIGH,
            "Reads SMS, including one-time codes used for account takeover.",
            "android.permission.READ_SMS",
        )
        add(
            Severity.HIGH,
            "Sends SMS, which can cost the user money and spread links from their number.",
            "android.permission.SEND_SMS",
        )
        add(
            Severity.HIGH,
            "Reads the call log, which is private and used for identity checks.",
            "android.permission.READ_CALL_LOG",
        )
        add(
            Severity.HIGH,
            "Accessibility services can read every screen and act on the user's behalf.",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
        )
        add(
            Severity.HIGH,
            "Device administrator rights can wipe or lock the device.",
            "android.permission.BIND_DEVICE_ADMIN",
        )
        add(
            Severity.HIGH,
            "Location in the background is invisible to the user while it runs.",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
        )
        add(
            Severity.MEDIUM,
            "Precise location reveals where the user lives and works.",
            "android.permission.ACCESS_FINE_LOCATION",
        )
        add(
            Severity.LOW,
            "Approximate location is less precise but still personal.",
            "android.permission.ACCESS_COARSE_LOCATION",
        )
        add(Severity.MEDIUM, "Camera access to the user's surroundings.", "android.permission.CAMERA")
        add(Severity.MEDIUM, "Microphone access to the user's surroundings.", "android.permission.RECORD_AUDIO")
        add(Severity.MEDIUM, "Reads the user's contact list.", "android.permission.READ_CONTACTS")
        add(Severity.MEDIUM, "Writes to the user's contact list.", "android.permission.WRITE_CONTACTS")
        add(Severity.MEDIUM, "Reads the device call state and identifiers.", "android.permission.READ_PHONE_STATE")
        add(Severity.MEDIUM, "Places calls without further confirmation.", "android.permission.CALL_PHONE")
        add(
            Severity.MEDIUM,
            "Reads shared storage, which holds photos, documents and downloads.",
            "android.permission.READ_EXTERNAL_STORAGE",
        )
        add(
            Severity.MEDIUM,
            "Writes shared storage, which can modify or destroy user files.",
            "android.permission.WRITE_EXTERNAL_STORAGE",
        )
        add(Severity.MEDIUM, "Reads images from shared storage.", "android.permission.READ_MEDIA_IMAGES")
        add(Severity.MEDIUM, "Reads video from shared storage.", "android.permission.READ_MEDIA_VIDEO")
        add(Severity.MEDIUM, "Reads audio from shared storage.", "android.permission.READ_MEDIA_AUDIO")
        add(
            Severity.LOW,
            "Enumerates installed apps, which builds a fingerprint of the user's device.",
            "android.permission.QUERY_ALL_PACKAGES",
        )
        add(Severity.LOW, "Reads usage statistics for other apps.", "android.permission.PACKAGE_USAGE_STATS")
        add(Severity.LOW, "Posts notifications the user may not expect.", "android.permission.POST_NOTIFICATIONS")
        add(Severity.LOW, "Starts itself at boot without the user opening it.", "android.permission.RECEIVE_BOOT_COMPLETED")
        add(Severity.LOW, "Runs work in the background past the app's lifecycle.", "android.permission.FOREGROUND_SERVICE")
        add(Severity.LOW, "Keeps the device awake.", "android.permission.WAKE_LOCK")
        add(Severity.LOW, "Schedules exact alarms that fire at a set time.", "android.permission.SCHEDULE_EXACT_ALARM")
        add(Severity.LOW, "Reads body sensors.", "android.permission.BODY_SENSORS")
        add(Severity.LOW, "Scans for nearby Bluetooth devices.", "android.permission.BLUETOOTH_SCAN")
        add(Severity.LOW, "Connects to nearby Bluetooth devices.", "android.permission.BLUETOOTH_CONNECT")
    }

    fun lookup(name: String): DangerousPermission? = byName[name.trim()]

    /** Permissions declared by a manifest that this catalog considers sensitive. */
    fun declaredDangerous(names: Collection<String>): List<DangerousPermission> =
        names.mapNotNull { lookup(it) }.sortedBy { it.severity.rank }
}
