package com.aether.app.engineeringlab.release

import com.aether.app.engineeringlab.security.Severity

/** One release-readiness result. */
data class ReleaseCheck(
    val id: String,
    val title: String,
    val severity: Severity,
    val detail: String,
    val remediation: String,
    val file: String = "",
    val line: Int = 0,
)

/** Everything the release page needs for one app module. */
data class ReleaseReport(
    val config: ReleaseConfig,
    val checks: List<ReleaseCheck>,
    val changelog: String? = null,
    val apkSize: ApkSizeReport? = null,
) {
    val blocking: List<ReleaseCheck> get() = checks.filter { it.severity == Severity.CRITICAL || it.severity == Severity.HIGH }
    val ready: Boolean get() = blocking.isEmpty()

    fun count(severity: Severity): Int = checks.count { it.severity == severity }
}

/**
 * Checks a parsed release configuration against the rules that decide whether shipping it is safe.
 *
 * Every rule states the consequence, not just the fact: "release is signed with the debug keystore"
 * is a finding, "anyone with the public debug key can sign an update your users will install" is the
 * reason it is critical.
 */
object ReleaseReadiness {

    private val versionNameShape = Regex("""^\d+\.\d+(\.\d+)?([-.][A-Za-z0-9.]+)?$""")

    fun check(config: ReleaseConfig): List<ReleaseCheck> {
        val checks = ArrayList<ReleaseCheck>()
        fun add(
            id: String,
            title: String,
            severity: Severity,
            detail: String,
            remediation: String,
            line: Int = 0,
        ) {
            checks += ReleaseCheck(id, title, severity, detail, remediation, config.sourceFile, line)
        }

        if (!config.hasReleaseBlock) {
            add(
                "release.no_release_block",
                "No release build type is configured",
                Severity.HIGH,
                "The build script has no release block, so a release build would use the defaults.",
                "Declare buildTypes.release explicitly with its signing, minification and debuggable settings.",
            )
        }

        val signing = config.releaseSigning
        when {
            signing == null -> add(
                "release.unsigned",
                "Release build has no signing config",
                Severity.CRITICAL,
                "buildTypes.release does not set signingConfig, so the release variant is unsigned and cannot be installed.",
                "Point signingConfig at a release keystore held outside the repository (CI secret or the device key store).",
                config.release["signingConfig"]?.line ?: 0,
            )
            signing.contains("debug", ignoreCase = true) -> add(
                "release.debug_signing",
                "Release is signed with the debug keystore",
                Severity.CRITICAL,
                "buildTypes.release uses the debug signing config. The debug key is public and shared, so anyone can sign an update that installs over this app.",
                "Create a dedicated release keystore, keep it out of the repository, and sign release builds with it.",
                config.release["signingConfig"]?.line ?: 0,
            )
            signing.contains("release", ignoreCase = true) -> add(
                "release.dedicated_signing",
                "Release uses a dedicated signing config",
                Severity.INFORMATIONAL,
                "buildTypes.release signs through a config of its own. Which keystore it resolves to depends on " +
                    "AETHER_RELEASE_KEYSTORE_PATH or the project's signing property, and it falls back to the " +
                    "stable debug key when neither is set.",
                "Run the build with -PstrictRelease so a missing release keystore fails the build instead of " +
                    "silently reusing the debug key.",
                config.release["signingConfig"]?.line ?: 0,
            )
        }

        if (config.releaseDebuggable == null && config.release["isDebuggable"] != null) {
            add(
                "release.debuggable_computed",
                "isDebuggable is computed at configure time",
                Severity.INFORMATIONAL,
                "isDebuggable is set to \"${config.release["isDebuggable"]?.value}\", so this check cannot tell whether release is debuggable.",
                "Confirm the expression evaluates to false for release builds.",
                config.release["isDebuggable"]?.line ?: 0,
            )
        }
        if (config.releaseDebuggable == true) {
            add(
                "release.debuggable",
                "Release build is debuggable",
                Severity.CRITICAL,
                "isDebuggable is true for the release build type, so a debugger can attach to a shipped app and read its memory.",
                "Set isDebuggable = false for release; a release certificate does not make a build non-debuggable.",
                config.release["isDebuggable"]?.line ?: 0,
            )
        }

        if (config.releaseSuffix != null) {
            add(
                "release.application_id_suffix",
                "Release application id has a suffix",
                Severity.HIGH,
                "The release build type sets applicationIdSuffix \"${config.releaseSuffix}\", so the release package id differs from the base id and installs beside the debug app.",
                "Keep the suffix on the debug build type only; a release that ships under a different package id breaks updates for existing users.",
                config.release["applicationIdSuffix"]?.line ?: 0,
            )
        }

        val minify = config.release["isMinifyEnabled"]
        when {
            minify == null -> add(
                "release.minify_disabled",
                "Minification is not set for release",
                Severity.MEDIUM,
                "The release build type does not set isMinifyEnabled, so the APK ships unshrunk and unobfuscated.",
                "Enable isMinifyEnabled and isShrinkResources for release, then keep the ProGuard rules the app needs.",
            )
            config.releaseMinify == false -> add(
                "release.minify_disabled",
                "Minification is off for release",
                Severity.MEDIUM,
                "isMinifyEnabled is false for the release build type, so the APK ships unshrunk and unobfuscated.",
                "Enable isMinifyEnabled and isShrinkResources for release, then keep the ProGuard rules the app needs.",
                minify.line,
            )
            config.releaseMinify == null -> add(
                "release.minify_computed",
                "Minification is computed at configure time",
                Severity.INFORMATIONAL,
                "isMinifyEnabled is set to \"${minify.value}\", so this check cannot tell whether release is minified.",
                "Confirm the expression evaluates to true for release builds.",
                minify.line,
            )
        }

        val versionCode = config.versionCode
        if (versionCode == null || versionCode <= 0) {
            add(
                "release.version_code",
                "versionCode is missing or not positive",
                Severity.HIGH,
                "defaultConfig does not declare a usable versionCode, so the store cannot order releases.",
                "Declare a positive versionCode and increase it for every release.",
            )
        }
        val versionName = config.versionName
        if (versionName.isNullOrBlank()) {
            add(
                "release.version_name",
                "versionName is missing",
                Severity.MEDIUM,
                "defaultConfig does not declare versionName.",
                "Declare a human-readable versionName such as 3.5.",
            )
        } else if (!versionNameShape.matches(versionName)) {
            add(
                "release.version_name_shape",
                "versionName is not a version",
                Severity.LOW,
                "versionName \"$versionName\" does not look like 3.5 or 3.5.1.",
                "Use a numeric version name so users and the store can compare releases.",
            )
        }

        if (config.applicationId.isNullOrBlank()) {
            add(
                "release.application_id",
                "applicationId is missing",
                Severity.HIGH,
                "defaultConfig does not declare applicationId.",
                "Declare the package id the app is published under; changing it later breaks updates.",
            )
        }
        if (config.namespace != null && config.applicationId != null && config.namespace != config.applicationId) {
            add(
                "release.namespace_mismatch",
                "namespace and applicationId differ",
                Severity.INFORMATIONAL,
                "namespace is ${config.namespace} and applicationId is ${config.applicationId}. This is legal, but every generated R and BuildConfig reference uses the namespace.",
                "Confirm the difference is intentional before publishing.",
            )
        }

        val manifestPackage = config.manifestPackage
        // The manifest's package attribute names the R class and the component classes, so it is
        // compared with the namespace. applicationId is the install identity and may legitimately
        // differ (a suffix, a variant, a rebrand), which is why comparing it with the manifest
        // package produced false alarms on projects that do exactly that.
        val expectedPackage = config.namespace ?: config.applicationId
        if (manifestPackage != null && expectedPackage != null && manifestPackage != expectedPackage) {
            add(
                "release.manifest_package_mismatch",
                "Manifest package differs from the namespace",
                Severity.HIGH,
                "AndroidManifest.xml declares package \"$manifestPackage\" while namespace is " +
                    "\"$expectedPackage\". The manifest package names the R class and the component " +
                    "classes, so a build that disagrees with it ships components under the wrong id.",
                "Remove the package attribute (AGP takes it from namespace) or make it match the namespace.",
            )
        }

        if (config.targetSdk != null && config.compileSdk != null && config.targetSdk < config.compileSdk) {
            add(
                "release.target_below_compile",
                "targetSdk is below compileSdk",
                Severity.INFORMATIONAL,
                "targetSdk ${config.targetSdk} is lower than compileSdk ${config.compileSdk}; the app opts out of behaviour changes newer than targetSdk.",
                "Raise targetSdk once the app is tested against the newer behaviour, since stores require a recent target.",
            )
        }

        return checks.sortedWith(compareBy({ it.severity.rank }, { it.id }))
    }
}
