package com.aether.app.engineeringlab.supply

import com.aether.app.engineeringlab.security.SecurityReportWriter
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Writes a dependency inventory as a CycloneDX or SPDX document.
 *
 * Both formats are emitted by hand for the same reason the security reports are: the output must be
 * identical on the JVM and on Android, must be byte-stable for the same input (so two exports can be
 * compared), and must not pull a schema library into the app. Only fields the formats require, plus
 * the package URL, are written; nothing about the project's own source leaves the device.
 */
object SbomWriter {

    private val timestampFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    fun toCycloneDx(
        inventory: DependencyInventory,
        projectName: String = "aether-project",
        generatedAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val dependencies = inventory.dependencies.sortedWith(compareBy({ it.ecosystem.label }, { it.name }, { it.version ?: "" }))
        val builder = StringBuilder(2048)
        builder.append("{\n")
        builder.append("  \"bomFormat\": \"CycloneDX\",\n")
        builder.append("  \"specVersion\": \"1.5\",\n")
        builder.append("  \"serialNumber\": \"").append(serial(inventory)).append("\",\n")
        builder.append("  \"version\": 1,\n")
        builder.append("  \"metadata\": {\n")
        builder.append("    \"timestamp\": \"").append(timestamp(generatedAtMillis)).append("\",\n")
        builder.append("    \"tools\": [{\"vendor\": \"Aether\", \"name\": \"Aether Supply Chain Auditor\", \"version\": \"1\"}],\n")
        builder.append("    \"component\": {\"type\": \"application\", \"name\": \"").append(escape(projectName)).append("\"}\n")
        builder.append("  },\n")
        builder.append("  \"components\": [")
        if (dependencies.isEmpty()) {
            builder.append("]\n}\n")
            return builder.toString()
        }
        builder.append('\n')
        dependencies.forEachIndexed { index, dependency ->
            builder.append("    {")
            builder.append("\"type\": \"library\", ")
            builder.append("\"bom-ref\": \"").append(escape(dependency.purl)).append("\", ")
            builder.append("\"group\": \"").append(escape(groupOf(dependency))).append("\", ")
            builder.append("\"name\": \"").append(escape(nameOf(dependency))).append("\", ")
            builder.append("\"version\": \"").append(escape(dependency.version.orEmpty())).append("\", ")
            builder.append("\"purl\": \"").append(escape(dependency.purl)).append("\", ")
            builder.append("\"scope\": \"required\"")
            dependency.license?.let { builder.append(", \"licenses\": [{\"license\": {\"id\": \"").append(escape(it)).append("\"}}]") }
            builder.append("}")
            if (index != dependencies.size - 1) builder.append(',')
            builder.append('\n')
        }
        builder.append("  ]\n}\n")
        return builder.toString()
    }

    fun toSpdx(
        inventory: DependencyInventory,
        projectName: String = "aether-project",
        generatedAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val dependencies = inventory.dependencies.sortedWith(compareBy({ it.ecosystem.label }, { it.name }, { it.version ?: "" }))
        val builder = StringBuilder(2048)
        builder.append("{\n")
        builder.append("  \"spdxVersion\": \"SPDX-2.3\",\n")
        builder.append("  \"dataLicense\": \"CC0-1.0\",\n")
        builder.append("  \"SPDXID\": \"SPDXRef-DOCUMENT\",\n")
        builder.append("  \"name\": \"").append(escape(projectName)).append("-sbom\",\n")
        builder.append("  \"documentNamespace\": \"https://aether.local/spdx/").append(serial(inventory).removePrefix("urn:uuid:")).append("\",\n")
        builder.append("  \"creationInfo\": {\"created\": \"").append(timestamp(generatedAtMillis))
            .append("\", \"creators\": [\"Tool: Aether-Supply-Chain-Auditor-1\"]},\n")
        builder.append("  \"packages\": [")
        if (dependencies.isEmpty()) {
            builder.append("]\n}\n")
            return builder.toString()
        }
        builder.append('\n')
        dependencies.forEachIndexed { index, dependency ->
            builder.append("    {")
            builder.append("\"SPDXID\": \"SPDXRef-Package-").append(index + 1).append("\", ")
            builder.append("\"name\": \"").append(escape(dependency.name)).append("\", ")
            builder.append("\"versionInfo\": \"").append(escape(dependency.version.orEmpty())).append("\", ")
            builder.append("\"downloadLocation\": \"NOASSERTION\", ")
            builder.append("\"filesAnalyzed\": false, ")
            builder.append("\"licenseConcluded\": \"NOASSERTION\", ")
            builder.append("\"licenseDeclared\": \"").append(escape(dependency.license ?: "NOASSERTION")).append("\", ")
            builder.append("\"supplier\": \"NOASSERTION\", ")
            builder.append("\"externalRefs\": [{\"referenceCategory\": \"PACKAGE-MANAGER\", \"referenceType\": \"purl\", ")
            builder.append("\"referenceLocator\": \"").append(escape(dependency.purl)).append("\"}]")
            builder.append("}")
            if (index != dependencies.size - 1) builder.append(',')
            builder.append('\n')
        }
        builder.append("  ]\n}\n")
        return builder.toString()
    }

    /** Stable per inventory, so exporting twice from the same project produces the same document. */
    internal fun serial(inventory: DependencyInventory): String {
        val joined = inventory.dependencies.map { it.purl }.sorted().joinToString(",")
        val digest = MessageDigest.getInstance("SHA-256").digest(joined.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "urn:uuid:" + hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) +
            "-" + hex.substring(16, 20) + "-" + hex.substring(20, 32)
    }

    private fun groupOf(dependency: Dependency): String =
        if (dependency.ecosystem == Ecosystem.GRADLE || dependency.ecosystem == Ecosystem.MAVEN) {
            dependency.name.substringBefore(':', "")
        } else ""

    private fun nameOf(dependency: Dependency): String =
        if (dependency.ecosystem == Ecosystem.GRADLE || dependency.ecosystem == Ecosystem.MAVEN) {
            dependency.name.substringAfter(':', dependency.name)
        } else dependency.name

    private fun timestamp(millis: Long): String = timestampFormat.format(Instant.ofEpochMilli(millis))

    private fun escape(value: String): String = SecurityReportWriter.escapeJson(value)
}
