package com.aether.app.engineeringlab.supply

/**
 * A dependency as declared in the project, before any network lookup.
 *
 * [name] is the coordinate in its ecosystem's own form (`group:artifact` for Maven and Gradle,
 * the package name for npm and PyPI), because that is what the user sees in their build file and
 * what an advisory database keys on.
 */
data class Dependency(
    val ecosystem: Ecosystem,
    val name: String,
    val version: String?,
    val scope: DependencyScope,
    val sourceFile: String,
    val line: Int = 0,
    val declaredBy: String? = null,
    val license: String? = null,
) {
    /** Package URL, the identifier CycloneDX, SPDX and OSV all accept. */
    val purl: String
        get() = buildString {
            append("pkg:").append(ecosystem.purlType).append('/').append(name)
            version?.takeIf { it.isNotBlank() }?.let { append('@').append(it) }
        }

    val displayName: String get() = if (version.isNullOrBlank()) name else "$name:$version"
}

enum class Ecosystem(val label: String, val purlType: String, val osvName: String) {
    GRADLE("Gradle", "maven", "Maven"),
    MAVEN("Maven", "maven", "Maven"),
    NPM("npm", "npm", "npm"),
    PYTHON("PyPI", "pypi", "PyPI"),
}

enum class DependencyScope { DIRECT, TRANSITIVE, UNKNOWN }

/** Everything one discovery pass found, plus the files it could not read. */
data class DependencyInventory(
    val dependencies: List<Dependency>,
    val filesRead: List<String>,
    val warnings: List<String> = emptyList(),
) {
    val direct: List<Dependency> get() = dependencies.filter { it.scope == DependencyScope.DIRECT }
    val transitive: List<Dependency> get() = dependencies.filter { it.scope == DependencyScope.TRANSITIVE }
    val withoutVersion: List<Dependency> get() = dependencies.filter { it.version.isNullOrBlank() }

    fun byEcosystem(): Map<Ecosystem, List<Dependency>> = dependencies.groupBy { it.ecosystem }
}

/**
 * Reads dependency declarations out of the build files a project actually has.
 *
 * It reads files, not a resolved graph: without running Gradle or npm there is no way to know the
 * final resolved versions, so a version managed by a platform or a parent POM comes back as null
 * and is listed under "version unknown" instead of being invented. Direct dependencies are parsed
 * from the declaration; transitive ones only where the project already stores a lock file.
 */
object DependencyParsers {

    private val gradleCoordinate = Regex(
        """\b(implementation|api|compileOnly|compileOnlyApi|runtimeOnly|annotationProcessor|kapt|ksp|classpath|testImplementation|testRuntimeOnly|androidTestImplementation|debugImplementation|releaseImplementation)\s*\(\s*(?:platform\s*\(\s*)?["']([A-Za-z0-9_.\-]+):([A-Za-z0-9_.\-]+)(?::([^"']+))?["']""",
    )
    private val gradleCatalogRef = Regex(
        """\b(implementation|api|compileOnly|compileOnlyApi|runtimeOnly|annotationProcessor|kapt|ksp|classpath|testImplementation|testRuntimeOnly|androidTestImplementation|debugImplementation|releaseImplementation)\s*\(\s*(?:platform\s*\(\s*)?libs\.([A-Za-z0-9_.]+)""",
    )

    fun gradle(path: String, text: String, catalog: GradleVersionCatalog? = null): List<Dependency> {
        val findings = ArrayList<Dependency>()
        val lineStarts = lineStarts(text)
        gradleCoordinate.findAll(text).forEach { match ->
            val group = match.groupValues[2]
            val artifact = match.groupValues[3]
            val version = match.groupValues[4].takeIf { it.isNotBlank() }
            findings += Dependency(
                ecosystem = Ecosystem.GRADLE,
                name = "$group:$artifact",
                version = version,
                scope = DependencyScope.DIRECT,
                sourceFile = path,
                line = lineFromStarts(lineStarts, match.range.first),
            )
        }
        gradleCatalogRef.findAll(text).forEach { match ->
            val alias = match.groupValues[2].replace('.', '-')
            val entry = catalog?.libraries?.get(alias) ?: catalog?.libraries?.get(match.groupValues[2])
            findings += Dependency(
                ecosystem = Ecosystem.GRADLE,
                name = entry?.module ?: "libs.${match.groupValues[2]}",
                version = entry?.version,
                scope = DependencyScope.DIRECT,
                sourceFile = path,
                line = lineFromStarts(lineStarts, match.range.first),
            )
        }
        return findings.distinctBy { it.name to it.version }
    }

    fun mavenPom(path: String, text: String): List<Dependency> {
        val lineStarts = lineStarts(text)
        val block = Regex("""<dependency>(.*?)</dependency>""", setOf(RegexOption.DOT_MATCHES_ALL))
        return block.findAll(text).mapNotNull { match ->
            val body = match.groupValues[1]
            val group = tag(body, "groupId") ?: return@mapNotNull null
            val artifact = tag(body, "artifactId") ?: return@mapNotNull null
            val scope = tag(body, "scope")
            Dependency(
                ecosystem = Ecosystem.MAVEN,
                name = "$group:$artifact",
                version = tag(body, "version"),
                scope = DependencyScope.DIRECT,
                sourceFile = path,
                line = lineFromStarts(lineStarts, match.range.first),
                license = null,
            ).let { if (scope == "test") it.copy(scope = DependencyScope.DIRECT) else it }
        }.toList()
    }

    fun npmPackageJson(path: String, text: String): List<Dependency> {
        val lineStarts = lineStarts(text)
        val results = ArrayList<Dependency>()
        for (section in listOf("dependencies", "devDependencies", "peerDependencies", "optionalDependencies")) {
            val body = blockAfter(text, "\"$section\"") ?: continue
            val sectionOffset = text.indexOf("\"$section\"")
            Regex("""^\s*"([^"]+)"\s*:\s*"([^"]+)"""", setOf(RegexOption.MULTILINE)).let { pattern ->
                pattern.findAll(body).forEach { match ->
                    results += Dependency(
                        ecosystem = Ecosystem.NPM,
                        name = match.groupValues[1],
                        version = cleanRange(match.groupValues[2]),
                        scope = DependencyScope.DIRECT,
                        sourceFile = path,
                        line = lineFromStarts(lineStarts, sectionOffset + match.range.first),
                    )
                }
            }
        }
        return results
    }

    /**
     * npm lock file v2/v3 stores the resolved tree under "packages". Each entry carries the
     * dependency's own version and licence, which is the only place a dependency licence is stated
     * without fetching anything.
     */
    fun npmPackageLock(path: String, text: String): List<Dependency> {
        val lineStarts = lineStarts(text)
        val entry = Regex(""""node_modules/([^"]+)"\s*:\s*\{([^{}]*)}""")
        return entry.findAll(text).map { match ->
            val body = match.groupValues[2]
            Dependency(
                ecosystem = Ecosystem.NPM,
                name = match.groupValues[1],
                version = Regex(""""version"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1),
                scope = DependencyScope.TRANSITIVE,
                sourceFile = path,
                line = lineFromStarts(lineStarts, match.range.first),
                license = Regex(""""license"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1),
            )
        }.toList()
    }

    fun requirementsTxt(path: String, text: String): List<Dependency> {
        val results = ArrayList<Dependency>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith("-")) return@forEachIndexed
            val match = Regex("""^([A-Za-z0-9_.\-]+)\s*(?:\[[^\]]*\])?\s*(?:[=><!~]=?\s*([A-Za-z0-9_.\-*+]+))?""").find(line)
                ?: return@forEachIndexed
            val name = match.groupValues[1]
            val version = match.groupValues[2].takeIf { it.isNotBlank() }
            results += Dependency(
                ecosystem = Ecosystem.PYTHON,
                name = name,
                version = version,
                scope = DependencyScope.DIRECT,
                sourceFile = path,
                line = index + 1,
            )
        }
        return results
    }

    fun pyprojectToml(path: String, text: String): List<Dependency> {
        val lineStarts = lineStarts(text)
        val array = Regex("""(?s)dependencies\s*=\s*\[(.*?)]""").find(text) ?: return emptyList()
        val bodyOffset = array.range.first
        return Regex(""""([A-Za-z0-9_.\-]+)\s*([^"]*)"""").findAll(array.groupValues[1]).mapNotNull { match ->
            val name = match.groupValues[1]
            val spec = match.groupValues[2]
            val version = Regex("""[=<>~!]+\s*([A-Za-z0-9_.\-]+)""").find(spec)?.groupValues?.get(1)
            Dependency(
                ecosystem = Ecosystem.PYTHON,
                name = name,
                version = version,
                scope = DependencyScope.DIRECT,
                sourceFile = path,
                line = lineFromStarts(lineStarts, bodyOffset + match.range.first),
            )
        }.toList()
    }

    private fun tag(body: String, name: String): String? =
        Regex("<$name>([^<]+)</$name>").find(body)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    /** The text between the `{` that follows [key] and its matching `}`. */
    private fun blockAfter(text: String, key: String): String? {
        val keyIndex = text.indexOf(key)
        if (keyIndex < 0) return null
        val start = text.indexOf('{', keyIndex)
        if (start < 0) return null
        var depth = 0
        for (index in start until text.length) {
            when (text[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start + 1, index)
                }
            }
        }
        return null
    }

    /** `^4.17.21` and `~1.2.3` describe a range; the bare version is what an advisory keys on. */
    fun cleanRange(range: String): String {
        val trimmed = range.trim()
        if (trimmed.startsWith("workspace:") || trimmed.startsWith("file:") || trimmed.startsWith("git")) return trimmed
        return trimmed.trimStart('^', '~', '>', '<', '=', 'v')
    }

    private fun lineStarts(text: String): IntArray {
        val starts = ArrayList<Int>(text.length / 40 + 1)
        starts.add(0)
        for (index in text.indices) if (text[index] == '\n') starts.add(index + 1)
        return starts.toIntArray()
    }

    private fun lineFromStarts(starts: IntArray, offset: Int): Int {
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (starts[mid] <= offset) low = mid else high = mid - 1
        }
        return low + 1
    }
}

/**
 * The subset of `gradle/libs.versions.toml` needed to turn `implementation(libs.foo.bar)` into a
 * coordinate. Aliases in the catalog use dashes; Kotlin DSL accessors use dots, so both spellings
 * are indexed.
 */
data class GradleVersionCatalog(val versions: Map<String, String>, val libraries: Map<String, CatalogLibrary>) {

    data class CatalogLibrary(val module: String, val version: String?)

    companion object {
        fun parse(text: String): GradleVersionCatalog {
            val versions = LinkedHashMap<String, String>()
            val libraries = LinkedHashMap<String, CatalogLibrary>()
            var section = ""
            for (raw in text.lines()) {
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) continue
                if (line.startsWith("[")) {
                    section = line.trim('[', ']').trim()
                    continue
                }
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trim()
                if (key.isEmpty() || value.isEmpty()) continue
                when (section) {
                    "versions" -> versions[key] = value.trim('"')
                    "libraries" -> {
                        val library = parseLibrary(value, versions) ?: continue
                        libraries[key] = library
                        libraries[key.replace('-', '.')] = library
                    }
                }
            }
            return GradleVersionCatalog(versions, libraries)
        }

        private fun parseLibrary(value: String, versions: Map<String, String>): CatalogLibrary? {
            if (!value.startsWith("{")) {
                val parts = value.trim('"').split(':')
                if (parts.size >= 2) return CatalogLibrary("${parts[0]}:${parts[1]}", parts.getOrNull(2))
                return null
            }
            val module = Regex("""module\s*=\s*"([^"]+)"""").find(value)?.groupValues?.get(1)
            val group = Regex("""group\s*=\s*"([^"]+)"""").find(value)?.groupValues?.get(1)
            val name = Regex("""\bname\s*=\s*"([^"]+)"""").find(value)?.groupValues?.get(1)
            val inline = Regex("""\bversion\s*=\s*"([^"]+)"""").find(value)?.groupValues?.get(1)
            val ref = Regex("""version\.ref\s*=\s*"([^"]+)"""").find(value)?.groupValues?.get(1)
            val coordinate = module ?: if (group != null && name != null) "$group:$name" else null
            return coordinate?.let { CatalogLibrary(it, inline ?: ref?.let { key -> versions[key] }) }
        }
    }
}
