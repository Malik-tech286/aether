package com.aether.app.engineeringlab.supply

/** How a licence constrains shipping the app. Ordered from least to most restrictive. */
enum class LicenseCategory(val label: String, val rank: Int) {
    PUBLIC_DOMAIN("Public domain", 0),
    PERMISSIVE("Permissive", 1),
    WEAK_COPYLEFT("Weak copyleft", 2),
    STRONG_COPYLEFT("Strong copyleft", 3),
    NETWORK_COPYLEFT("Network copyleft", 4),
    PROPRIETARY("Proprietary", 5),
    UNKNOWN("Unknown", 6),
}

/** Where the app is distributed, because that decides which licence obligations bite. */
enum class Distribution { PLAY_STORE, SIDELOAD, OPEN_SOURCE }

/**
 * Turns a declared licence string into a category and, when it matters, a concrete obligation.
 *
 * This is a warning system, not legal advice, and it says so: the text it produces points at the
 * obligation ("GPL code in a closed APK requires releasing the app under GPL") rather than
 * pretending to be a clearance.
 */
object LicenseCatalog {

    data class Classification(val id: String, val category: LicenseCategory)

    fun classify(raw: String?): Classification {
        val value = raw?.trim()?.trim('"', '\'')?.takeIf { it.isNotEmpty() }
            ?: return Classification("unknown", LicenseCategory.UNKNOWN)
        val lower = value.lowercase()
        return when {
            lower in setOf("unlicensed", "proprietary", "commercial", "all rights reserved") ->
                Classification(value, LicenseCategory.PROPRIETARY)
            lower.contains("agpl") -> Classification(value, LicenseCategory.NETWORK_COPYLEFT)
            lower.contains("lgpl") -> Classification(value, LicenseCategory.WEAK_COPYLEFT)
            lower.contains("gpl") -> Classification(value, LicenseCategory.STRONG_COPYLEFT)
            lower.contains("mpl") || lower.contains("mozilla public") -> Classification(value, LicenseCategory.WEAK_COPYLEFT)
            lower.contains("epl") || lower.contains("eclipse public") -> Classification(value, LicenseCategory.WEAK_COPYLEFT)
            lower.contains("cddl") -> Classification(value, LicenseCategory.WEAK_COPYLEFT)
            lower.contains("unlicense") || lower.contains("cc0") || lower.contains("public domain") ->
                Classification(value, LicenseCategory.PUBLIC_DOMAIN)
            lower.contains("apache") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.contains("mit") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.contains("bsd") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.contains("isc") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.contains("zlib") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.contains("wtfpl") -> Classification(value, LicenseCategory.PERMISSIVE)
            lower.startsWith("see license in") -> Classification(value, LicenseCategory.UNKNOWN)
            else -> Classification(value, LicenseCategory.UNKNOWN)
        }
    }

    /**
     * The obligation a category creates for this distribution channel, or null when there is
     * nothing the user has to act on. Wording stays concrete: what to do, not "review your licences".
     */
    fun obligation(category: LicenseCategory, distribution: Distribution): String? = when (category) {
        LicenseCategory.PUBLIC_DOMAIN, LicenseCategory.PERMISSIVE -> null
        LicenseCategory.WEAK_COPYLEFT -> when (distribution) {
            Distribution.PLAY_STORE, Distribution.SIDELOAD ->
                "Ship the library's licence text and any modifications to its files, and keep it as a separate module: weak copyleft covers the library, not the whole app."
            Distribution.OPEN_SOURCE -> null
        }
        LicenseCategory.STRONG_COPYLEFT ->
            "Strong copyleft: distributing an app that links this library requires releasing the whole app under the same licence and offering its source to everyone who receives the APK."
        LicenseCategory.NETWORK_COPYLEFT ->
            "Network copyleft: if users interact with this code over a network, they must be offered its source, not only the people who receive the APK."
        LicenseCategory.PROPRIETARY ->
            "The licence does not grant redistribution rights. Confirm a commercial licence covers shipping it in the app."
        LicenseCategory.UNKNOWN ->
            "The licence is not declared or not recognised. Find it before shipping; an undeclared dependency is an unverified obligation."
    }

    /** True when the category needs the user to do something before distribution. */
    fun needsAction(category: LicenseCategory, distribution: Distribution): Boolean =
        obligation(category, distribution) != null
}
