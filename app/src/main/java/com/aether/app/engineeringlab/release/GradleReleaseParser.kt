package com.aether.app.engineeringlab.release

/**
 * One `key = value` assignment found inside a Gradle build script, with the block path it sits in
 * (`android`, `android/defaultConfig`, `android/buildTypes/release`, ...) and its line number.
 */
data class GradleAssignment(val key: String, val value: String, val line: Int, val blockPath: List<String>) {
    val block: String get() = blockPath.joinToString("/")
}

/** The parts of an Android app module that decide what a release actually is. */
data class ReleaseConfig(
    val sourceFile: String,
    val namespace: String?,
    val applicationId: String?,
    val versionCode: Int?,
    val versionName: String?,
    val minSdk: Int?,
    val targetSdk: Int?,
    val compileSdk: Int?,
    val release: Map<String, GradleAssignment>,
    val debug: Map<String, GradleAssignment>,
    val defaultConfig: Map<String, GradleAssignment>,
    val hasReleaseBlock: Boolean,
    val hasDebugBlock: Boolean,
    /** The `package` attribute of the module's manifest, when it still declares one. */
    val manifestPackage: String? = null,
) {
    /** The assignment a release build reads for [key]: the release block wins over defaultConfig. */
    fun defaultConfigAssignment(key: String): GradleAssignment? = release[key] ?: defaultConfig[key]

    val releaseSigning: String? get() = release["signingConfig"]?.value
    val releaseDebuggable: Boolean? get() = release["isDebuggable"]?.value?.toBooleanStrictOrNull()
    val releaseMinify: Boolean? get() = release["isMinifyEnabled"]?.value?.toBooleanStrictOrNull()
    val releaseSuffix: String? get() = release["applicationIdSuffix"]?.value
    val debugSuffix: String? get() = debug["applicationIdSuffix"]?.value
}

/**
 * Reads a Gradle build script without evaluating it.
 *
 * Evaluating would need Gradle, a JDK and the project's plugins on the device; a text pass answers
 * the questions a release check asks (what is the version, is release signed with a debug key, is
 * it debuggable, is it minified) and can run anywhere. It tracks `name {` blocks with a brace
 * counter, so `android { buildTypes { release { ... } } }` is attributed correctly.
 */
object GradleReleaseParser {

    private val assignment = Regex("""^\s*([A-Za-z_][A-Za-z0-9_.]*)\s*=\s*(.+?)\s*$""")
    private val blockOpen = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*\{\s*$""")
    /** `create("release") {` and `getByName("release") {` open a block named by their string argument. */
    private val callBlockOpen = Regex("""^\s*[A-Za-z_][A-Za-z0-9_]*\s*\(\s*"([^"]+)"\s*\)\s*\{\s*$""")
    private val dslCall = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*\((.*)\)\s*$""")
    /**
     * Groovy build scripts assign without `=` (`versionCode 46`). Only keys the release checks read are
     * accepted in that form, so a stray method call is never mistaken for an assignment.
     */
    private val groovyAssignment = Regex("""^\s*([A-Za-z_][A-Za-z0-9_.]*)\s+([^=].*?)\s*$""")
    private val keyAliases = mapOf(
        "minSdkVersion" to "minSdk",
        "targetSdkVersion" to "targetSdk",
        "compileSdkVersion" to "compileSdk",
        "minifyEnabled" to "isMinifyEnabled",
        "shrinkResources" to "isShrinkResources",
        "debuggable" to "isDebuggable",
    )
    private val groovyKeys = setOf(
        "versionCode", "versionName", "minSdk", "minSdkVersion", "targetSdk", "targetSdkVersion",
        "compileSdk", "compileSdkVersion", "applicationId", "namespace", "applicationIdSuffix",
        "signingConfig", "minifyEnabled", "isMinifyEnabled", "shrinkResources", "isShrinkResources",
        "debuggable", "isDebuggable",
    )

    fun parse(path: String, text: String): ReleaseConfig {
        val assignments = ArrayList<GradleAssignment>()
        val stack = ArrayDeque<String>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.substringBefore("//").trim()
            if (line.isEmpty()) return@forEachIndexed
            // A closing line can close more than one block (`} }`), so every brace counts.
            val closes = line.takeWhile { it == '}' || it.isWhitespace() }.count { it == '}' }
            if (closes > 0) {
                repeat(closes) { if (stack.isNotEmpty()) stack.removeLast() }
                if (line.length <= closes) return@forEachIndexed
            }
            val body = line.trimStart('}', ' ', '\t')
            when {
                body.isEmpty() -> return@forEachIndexed
                blockOpen.matches(body) -> stack.addLast(blockOpen.find(body)!!.groupValues[1])
                callBlockOpen.matches(body) -> stack.addLast(callBlockOpen.find(body)!!.groupValues[1])
                else -> {
                    val match = assignment.find(body)
                    val groovy = if (match == null) groovyAssignment.find(body) else null
                    val key = match?.groupValues?.get(1) ?: groovy?.groupValues?.get(1)
                    val value = match?.groupValues?.get(2) ?: groovy?.groupValues?.get(2)
                    if (key != null && value != null && (match != null || key in groovyKeys)) {
                        assignments += GradleAssignment(
                            // Groovy spells some keys differently from the Kotlin DSL; both mean the
                            // same build setting, so they are stored under one name.
                            key = keyAliases[key] ?: key,
                            value = value.trim().trim('"'),
                            line = index + 1,
                            blockPath = stack.toList(),
                        )
                    }
                }
            }
        }
        fun first(keys: List<String>, predicate: (GradleAssignment) -> Boolean = { true }): GradleAssignment? =
            assignments.firstOrNull { assignment -> assignment.key in keys && predicate(assignment) }

        val defaultConfig = assignments.filter { it.blockPath.lastOrNull() == "defaultConfig" }
        fun inDefaultConfig(key: String): String? =
            defaultConfig.firstOrNull { it.key == key }?.value

        val releaseBlock = assignments.filter { it.blockPath.lastOrNull() == "release" }
        val debugBlock = assignments.filter { it.blockPath.lastOrNull() == "debug" }
        val hasRelease = assignments.any { it.blockPath.lastOrNull() == "release" } ||
            Regex("""(?m)^\s*release\s*\{""").containsMatchIn(text) ||
            Regex("""create\(\s*"release"\s*\)\s*\{""").containsMatchIn(text)

        return ReleaseConfig(
            sourceFile = path,
            namespace = first(listOf("namespace"))?.value,
            applicationId = inDefaultConfig("applicationId") ?: first(listOf("applicationId"))?.value,
            versionCode = (inDefaultConfig("versionCode") ?: first(listOf("versionCode"))?.value)?.toIntOrNull(),
            versionName = inDefaultConfig("versionName") ?: first(listOf("versionName"))?.value,
            minSdk = (inDefaultConfig("minSdk") ?: first(listOf("minSdk"))?.value)?.toIntOrNull(),
            targetSdk = (inDefaultConfig("targetSdk") ?: first(listOf("targetSdk"))?.value)?.toIntOrNull(),
            compileSdk = first(listOf("compileSdk"))?.value?.toIntOrNull(),
            release = releaseBlock.associateBy { it.key },
            debug = debugBlock.associateBy { it.key },
            defaultConfig = defaultConfig.associateBy { it.key },
            hasReleaseBlock = hasRelease,
            hasDebugBlock = debugBlock.isNotEmpty(),
        )
    }

    /** The `applicationId` a release APK carries: the base id plus any release suffix. */
    fun releaseApplicationId(config: ReleaseConfig): String? {
        val base = config.applicationId ?: return null
        val suffix = config.releaseSuffix ?: return base
        return base + suffix
    }
}
