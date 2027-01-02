package com.aether.app.engineeringlab.supply

import com.aether.app.engineeringlab.security.ProjectSource

/** A licence obligation for one dependency. */
data class LicenseFinding(
    val dependency: Dependency,
    val category: LicenseCategory,
    val obligation: String?,
)

/** Everything one audit found. */
data class SupplyChainReport(
    val inventory: DependencyInventory,
    val licenses: List<LicenseFinding>,
    val advisories: List<DependencyAdvisory>,
    val distribution: Distribution,
    val warnings: List<String> = emptyList(),
) {
    val needsAction: List<LicenseFinding> get() = licenses.filter { it.obligation != null }

    val withAdvisories: Int get() = advisories.size

    val criticalAdvisories: Int
        get() = advisories.count { DependencyAdvisory.severityRank(it.highestSeverity) <= 1 }
}

/**
 * Discovers dependencies from the project's own build files, classifies their licences and folds in
 * advisories when the user asked for a network lookup.
 *
 * Discovery reads files rather than running a package manager: no Gradle, npm or pip is required on
 * the device, nothing executes, and the result says what it actually knows (a version managed by a
 * platform comes back empty rather than guessed).
 */
class SupplyChainAuditor(private val distribution: Distribution = Distribution.PLAY_STORE) {

    fun discover(source: ProjectSource): DependencyInventory {
        val files = source.files().toList()
        val catalog = files.firstOrNull { it.path.endsWith("gradle/libs.versions.toml") || it.path.endsWith("libs.versions.toml") }
            ?.let { GradleVersionCatalog.parse(it.text) }
        val dependencies = ArrayList<Dependency>()
        val read = ArrayList<String>()
        val warnings = ArrayList<String>()

        for (file in files) {
            val name = file.path.substringAfterLast('/')
            when {
                name == "libs.versions.toml" -> read += file.path
                name == "build.gradle.kts" || name == "build.gradle" || name == "settings.gradle.kts" || name == "settings.gradle" -> {
                    read += file.path
                    dependencies += DependencyParsers.gradle(file.path, file.text, catalog)
                }
                name == "pom.xml" -> {
                    read += file.path
                    dependencies += DependencyParsers.mavenPom(file.path, file.text)
                }
                name == "package.json" -> {
                    read += file.path
                    // The licence field at the top of package.json describes this project, not its
                    // dependencies, so it is not attached to them.
                    dependencies += DependencyParsers.npmPackageJson(file.path, file.text)
                }
                name == "package-lock.json" -> {
                    read += file.path
                    dependencies += DependencyParsers.npmPackageLock(file.path, file.text)
                }
                name == "requirements.txt" -> {
                    read += file.path
                    dependencies += DependencyParsers.requirementsTxt(file.path, file.text)
                }
                name == "pyproject.toml" -> {
                    read += file.path
                    dependencies += DependencyParsers.pyprojectToml(file.path, file.text)
                }
            }
        }

        if (dependencies.isEmpty() && read.isEmpty()) {
            warnings += "No Gradle, Maven, npm or Python build file was found in this project."
        }
        if (catalog == null && dependencies.any { it.name.startsWith("libs.") }) {
            warnings += "Some Gradle dependencies use version-catalog aliases and the catalog file was not found, so their coordinates are unresolved."
        }
        val merged = merge(dependencies.filter { it.name.isNotBlank() && !it.name.startsWith("libs.") })
            .sortedWith(compareBy({ it.ecosystem.label }, { it.name }))
        return DependencyInventory(merged, read.distinct().sorted(), warnings)
    }

    /**
     * One entry per coordinate. A dependency declared in `package.json` and resolved in the lock
     * file is the same dependency: the declaration decides the scope, the lock entry supplies the
     * resolved version and licence it is the only place to state.
     */
    private fun merge(dependencies: List<Dependency>): List<Dependency> =
        dependencies.groupBy { it.ecosystem to it.name }.map { (_, group) ->
            val direct = group.firstOrNull { it.scope == DependencyScope.DIRECT }
            val base = direct ?: group.first()
            base.copy(
                version = group.firstOrNull { !it.version.isNullOrBlank() }?.version ?: base.version,
                license = group.firstOrNull { !it.license.isNullOrBlank() }?.license ?: base.license,
            )
        }

    fun audit(
        inventory: DependencyInventory,
        advisories: List<DependencyAdvisory> = emptyList(),
    ): SupplyChainReport {
        val declared = inventory.dependencies.filter { !it.license.isNullOrBlank() }
        val undeclared = inventory.dependencies.size - declared.size
        val licenses = declared.map { dependency ->
            val classification = LicenseCatalog.classify(dependency.license)
            LicenseFinding(
                dependency = dependency,
                category = classification.category,
                obligation = LicenseCatalog.obligation(classification.category, distribution),
            )
        }.filter { it.category != LicenseCategory.PERMISSIVE }
        val warnings = inventory.warnings.toMutableList()
        if (undeclared > 0) {
            // A build file does not state the licence of a Maven or Gradle dependency, and inventing
            // one would be worse than saying so. One aggregate line keeps the report readable.
            warnings += "$undeclared dependencies do not declare a licence in the files that are " +
                "available offline (Maven and Gradle coordinates usually do not). Their licence " +
                "needs the published metadata to confirm."
        }
        return SupplyChainReport(
            inventory = inventory,
            licenses = licenses.sortedByDescending { it.category.rank },
            advisories = advisories.sortedBy { DependencyAdvisory.severityRank(it.highestSeverity) },
            distribution = distribution,
            warnings = warnings,
        )
    }
}
