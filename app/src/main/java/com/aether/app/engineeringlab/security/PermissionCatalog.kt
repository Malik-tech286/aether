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
        add(Severity.LOW, "Advertises this device over Bluetooth.", "android.permission.BLUETOOTH_ADVERTISE")
        add(Severity.MEDIUM, "Reads the location stored in a photo's EXIF data.", "android.permission.ACCESS_MEDIA_LOCATION")
        add(Severity.MEDIUM, "Reads the device phone number.", "android.permission.READ_PHONE_NUMBERS")
        add(Severity.MEDIUM, "Answers incoming calls without the user touching the phone.", "android.permission.ANSWER_PHONE_CALLS")
        add(Severity.HIGH, "Sees and can redirect outgoing calls.", "android.permission.PROCESS_OUTGOING_CALLS")
        add(Severity.HIGH, "Writes to the user's call log.", "android.permission.WRITE_CALL_LOG")
        add(Severity.HIGH, "Captures audio output of other apps.", "android.permission.CAPTURE_AUDIO_OUTPUT")
        add(Severity.HIGH, "Captures video output of other apps.", "android.permission.CAPTURE_VIDEO_OUTPUT")
        add(Severity.MEDIUM, "Reads the user's accounts on the device.", "android.permission.GET_ACCOUNTS")
        add(Severity.MEDIUM, "Tracks body sensors while the app is in the background.", "android.permission.BODY_SENSORS_BACKGROUND")
        add(Severity.MEDIUM, "Measures distance to nearby ultra-wideband devices.", "android.permission.UWB_RANGING")
        add(Severity.MEDIUM, "Asks the system to exempt the app from battery optimisation.", "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        add(Severity.LOW, "Detects physical activity such as walking.", "android.permission.ACTIVITY_RECOGNITION")
        add(Severity.LOW, "Reads and writes NFC tags.", "android.permission.NFC")
        add(Severity.LOW, "Shows an alert over the lock screen and other apps' notifications.", "android.permission.USE_FULL_SCREEN_INTENT")
        add(Severity.LOW, "Reads the device's do-not-disturb policy.", "android.permission.ACCESS_NOTIFICATION_POLICY")
        add(Severity.LOW, "Reads the photos the user selected rather than the whole library.", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        add(Severity.LOW, "Uses biometric authentication for the app's own prompt.", "android.permission.USE_BIOMETRIC")
        add(Severity.LOW, "Connects to nearby Bluetooth devices.", "android.permission.BLUETOOTH_CONNECT")
    }

    fun lookup(name: String): DangerousPermission? = byName[name.trim()]

    /** Permissions declared by a manifest that this catalog considers sensitive. */
    fun declaredDangerous(names: Collection<String>): List<DangerousPermission> =
        names.mapNotNull { lookup(it) }.sortedBy { it.severity.rank }
}
