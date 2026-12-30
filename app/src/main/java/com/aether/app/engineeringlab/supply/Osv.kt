package com.aether.app.engineeringlab.supply

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One advisory that affects a dependency the project uses. */
data class Advisory(
    val id: String,
    val summary: String,
    val severity: String?,
    val aliases: List<String> = emptyList(),
    val fixedVersion: String? = null,
)

/** A dependency with the advisories found for it. */
data class DependencyAdvisory(
    val dependency: Dependency,
    val advisories: List<Advisory>,
) {
    val highestSeverity: String
        get() = advisories.mapNotNull { it.severity }.minByOrNull { severityRank(it) } ?: "unknown"

    companion object {
        fun severityRank(severity: String): Int = when (severity.uppercase()) {
            "CRITICAL" -> 0
            "HIGH" -> 1
            "MODERATE", "MEDIUM" -> 2
            "LOW" -> 3
            else -> 4
        }
    }
}

/**
 * Where advisories come from. Implemented by [OsvClient] in the app; a fake is used in tests.
 */
interface VulnerabilitySource {
    suspend fun query(dependencies: List<Dependency>): List<DependencyAdvisory>
}

/**
 * Queries OSV (https://osv.dev) for the dependencies the project declares.
 *
 * What leaves the device is exactly the package name, version and ecosystem of each dependency, in
 * the `querybatch` request body built by [buildQueryBody]. No file path, no source line, no project
 * name and no secret is included, and the whole lookup is skipped when the user does not ask for it.
 * That is what the master prompt requires: advisory lookups without uploading the project.
 */
class OsvClient(
    private val post: suspend (url: String, body: String) -> String,
) : VulnerabilitySource {

    override suspend fun query(dependencies: List<Dependency>): List<DependencyAdvisory> {
        val queryable = dependencies.filter { !it.version.isNullOrBlank() && it.name.isNotBlank() }
        if (queryable.isEmpty()) return emptyList()
        val response = post(ENDPOINT, buildQueryBody(queryable))
        return parseResponse(response, queryable)
    }

    companion object {
        const val ENDPOINT = "https://api.osv.dev/v1/querybatch"

        /** The exact request body, so a test can assert that only coordinates leave the device. */
        fun buildQueryBody(dependencies: List<Dependency>): String {
            val queries = dependencies.joinToString(",") { dependency ->
                """{"package":{"name":${quote(dependency.name)},"ecosystem":${quote(dependency.ecosystem.osvName)}},"version":${quote(dependency.version.orEmpty())}}"""
            }
            return """{"queries":[$queries]}"""
        }

        fun parseResponse(response: String, dependencies: List<Dependency>): List<DependencyAdvisory> {
            val root = runCatching { Json.parseToJsonElement(response).jsonObject }.getOrNull() ?: return emptyList()
            val results = root["results"] as? JsonArray ?: return emptyList()
            val found = ArrayList<DependencyAdvisory>()
            results.forEachIndexed { index, element ->
                val dependency = dependencies.getOrNull(index) ?: return@forEachIndexed
                val vulns = (element.jsonObject["vulns"] as? JsonArray) ?: return@forEachIndexed
                if (vulns.isEmpty()) return@forEachIndexed
                val advisories = vulns.mapNotNull { parseAdvisory(it) }
                if (advisories.isNotEmpty()) found += DependencyAdvisory(dependency, advisories)
            }
            return found
        }

        private fun parseAdvisory(element: kotlinx.serialization.json.JsonElement): Advisory? {
            val object0 = element as? JsonObject ?: return null
            val id = object0["id"]?.jsonPrimitive?.contentOrNullSafe() ?: return null
            val summary = object0["summary"]?.jsonPrimitive?.contentOrNullSafe()
                ?: object0["details"]?.jsonPrimitive?.contentOrNullSafe()?.lineSequence()?.firstOrNull().orEmpty()
            val aliases = (object0["aliases"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNullSafe() } ?: emptyList()
            val severity = severityOf(object0)
            return Advisory(
                id = id,
                summary = summary.take(300),
                severity = severity,
                aliases = aliases,
                fixedVersion = fixedVersionOf(object0),
            )
        }

        private fun severityOf(element: JsonObject): String? {
            (element["database_specific"] as? JsonObject)?.get("severity")?.jsonPrimitive?.contentOrNullSafe()
                ?.let { return it.uppercase() }
            val severityArray = element["severity"] as? JsonArray
            severityArray?.firstOrNull()?.jsonObject?.get("score")?.jsonPrimitive?.contentOrNullSafe()?.let { score ->
                return when {
                    score.contains("CRITICAL", true) -> "CRITICAL"
                    score.contains("HIGH", true) -> "HIGH"
                    score.contains("MEDIUM", true) || score.contains("MODERATE", true) -> "MEDIUM"
                    score.contains("LOW", true) -> "LOW"
                    else -> null
                }
            }
            return null
        }

        private fun fixedVersionOf(element: JsonObject): String? {
            val affected = element["affected"] as? JsonArray ?: return null
            for (entry in affected) {
                val ranges = (entry as? JsonObject)?.get("ranges") as? JsonArray ?: continue
                for (range in ranges) {
                    val events = (range as? JsonObject)?.get("events") as? JsonArray ?: continue
                    for (event in events) {
                        val fixed = (event as? JsonObject)?.get("fixed")?.jsonPrimitive?.contentOrNullSafe()
                        if (!fixed.isNullOrBlank()) return fixed
                    }
                }
            }
            return null
        }

        private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
            runCatching { content }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }

        private fun quote(value: String): String =
            "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
