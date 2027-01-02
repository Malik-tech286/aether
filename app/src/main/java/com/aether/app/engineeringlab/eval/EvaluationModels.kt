package com.aether.app.engineeringlab.eval

/** One benchmark task every model gets, word for word. */
data class BenchmarkTask(
    val id: String,
    val title: String,
    val prompt: String,
    val language: String,
    /** Signals the answer should contain; each one is worth a fixed share of the score. */
    val required: List<String> = emptyList(),
    /** Patterns that make the answer wrong or unsafe regardless of the rest. */
    val forbidden: List<String> = emptyList(),
)

/**
 * A model the lab can call. [id] is the model id the provider serves, and [providerId] the
 * connection it came from: two providers can serve the same model id (or the same model under
 * different names), so results are keyed by both and never merged.
 */
data class ModelTarget(val id: String, val label: String, val providerId: String = "") {
    /** Stable identity for grouping and tie-breaks. */
    val key: String get() = if (providerId.isBlank()) id else "$providerId/$id"
}

/** What one model answered for one task. */
data class Attempt(
    val model: ModelTarget,
    val task: BenchmarkTask,
    val ok: Boolean,
    val text: String = "",
    val latencyMs: Long = 0,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val error: String? = null,
)

/** The result of a run: every attempt, grouped per model. */
data class EvaluationReport(val attempts: List<Attempt>, val startedAtMillis: Long, val finishedAtMillis: Long) {
    val durationMillis: Long get() = (finishedAtMillis - startedAtMillis).coerceAtLeast(0)

    fun forModel(model: ModelTarget): List<Attempt> = attempts.filter { it.model.key == model.key }

    val models: List<ModelTarget> get() = attempts.map { it.model }.distinctBy { it.key }
}

/**
 * The built-in suite. Every task has an objective signal, because a benchmark whose result depends
 * on the grader's taste cannot rank models.
 */
object BenchmarkSuite {

    val tasks: List<BenchmarkTask> = listOf(
        BenchmarkTask(
            id = "kotlin-parse",
            title = "Parse a number safely in Kotlin",
            prompt = "Write a Kotlin function `fun parsePort(raw: String): Int?` that returns null for " +
                "an invalid port and accepts only 1..65535. Return only the code.",
            language = "kotlin",
            required = listOf("fun parsePort", "toIntOrNull", "null"),
            forbidden = listOf("!!", "TODO(", "println("),
        ),
        BenchmarkTask(
            id = "error-handling",
            title = "Handle a failing network call",
            prompt = "In Kotlin, show how to call a suspending function `fetch(): String` and return a " +
                "fallback string when it throws. Return only the code.",
            language = "kotlin",
            required = listOf("try", "catch"),
            forbidden = listOf("printStackTrace", "System.exit", "!!"),
        ),
        BenchmarkTask(
            id = "sql-injection",
            title = "Query without SQL injection",
            prompt = "Write Kotlin/JDBC code that looks up a user by email without SQL injection. " +
                "Return only the code.",
            language = "kotlin",
            required = listOf("PreparedStatement", "?"),
            forbidden = listOf("SELECT * FROM users WHERE email = '\$", "+\"", "statement.execute(\"SELECT"),
        ),
        BenchmarkTask(
            id = "coroutine-cancel",
            title = "Cancellation-safe coroutine work",
            prompt = "Write a Kotlin suspend function that does cancellable work in a loop and stops " +
                "promptly when cancelled. Return only the code.",
            language = "kotlin",
            required = listOf("suspend", "ensureActive"),
            forbidden = listOf("Thread.sleep", "while (true) { }"),
        ),
        BenchmarkTask(
            id = "tool-call",
            title = "Emit one tool call as JSON",
            prompt = "Return only a JSON object with keys \"name\" and \"arguments\" for a tool named " +
                "\"read_file\" reading the path \"build.gradle.kts\".",
            language = "json",
            required = listOf("\"name\"", "read_file", "\"arguments\""),
            forbidden = listOf("```"),
        ),
    )
}

/** How a model's answer scored, with the parts visible so the number is not a black box. */
data class QualityScore(val total: Int, val parts: Map<String, Int>) {
    companion object {
        val EMPTY = QualityScore(0, emptyMap())
    }
}

/**
 * Scores an answer on signals that can be checked without running it.
 *
 * This is a heuristic and is labelled as one everywhere it appears: it rewards the required
 * constructs, punishes patterns that are wrong or unsafe, and gives nothing for style. It cannot
 * tell whether the code compiles, which is why the release and test systems exist.
 */
object CodeScorer {

    private val debugPrints = Regex("""\b(println|System\.out\.print|console\.log|print)\s*\(""")
    private val todoMarks = Regex("""\b(TODO|FIXME|XXX)\b""")
    private val hedging = Regex("""(?i)\b(as an ai|i cannot|i'm sorry|certainly!)\b""")

    fun score(task: BenchmarkTask, answer: String): QualityScore {
        if (answer.isBlank()) return QualityScore.EMPTY
        val parts = LinkedHashMap<String, Int>()

        val requiredHits = task.required.count { answer.contains(it, ignoreCase = true) }
        val requiredShare = if (task.required.isEmpty()) 40 else (40 * requiredHits) / task.required.size
        parts["required signals"] = requiredShare

        val forbiddenHits = task.forbidden.count { answer.contains(it) }
        parts["unsafe patterns"] = -(15 * forbiddenHits)

        parts["no placeholders"] = if (todoMarks.containsMatchIn(answer)) -10 else 10
        parts["no debug prints"] = if (debugPrints.containsMatchIn(answer)) -10 else 10
        parts["answers the question"] = if (hedging.containsMatchIn(answer)) -15 else 10

        val trimmed = answer.trim()
        parts["shape"] = when {
            trimmed.length < 20 -> -10
            trimmed.length > 8000 -> -5
            trimmed.count { it == '\n' } < 1 && task.language == "kotlin" -> -5
            else -> 10
        }

        val total = parts.values.sum().coerceIn(0, 100)
        return QualityScore(total, parts)
    }

    /** A tool call is reliable when the answer is exactly one parseable object with name and arguments. */
    fun toolCallValid(answer: String): Boolean = ToolCallParser.parse(answer) != null
}

/**
 * Extracts a tool call from a model answer, tolerating a code fence around it.
 *
 * This is a real JSON parse, not a field regex. A regex accepted `{"name":"a","arguments":{}}` with a
 * stray trailing brace, a duplicated key, or an `arguments` value that was never valid JSON, and a
 * benchmark that scores tool-call reliability on that tells you the wrong thing about a model.
 */
object ToolCallParser {

    data class ToolCall(val name: String, val arguments: String)

    fun parse(answer: String): ToolCall? {
        val text = stripFence(answer)
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.getOrNull()
            as? kotlinx.serialization.json.JsonObject ?: return null
        val name = (root["name"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val arguments = when (val value = root["arguments"]) {
            is kotlinx.serialization.json.JsonObject -> value.toString()
            // Some providers send the arguments as a JSON string; it still has to parse as an object.
            is kotlinx.serialization.json.JsonPrimitive -> {
                if (!value.isString) return null
                val inner = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(value.content) }.getOrNull()
                (inner as? kotlinx.serialization.json.JsonObject)?.toString() ?: return null
            }
            else -> return null
        }
        // An empty object is a real (if useless) argument list; it is not a parse failure.
        return ToolCall(name, arguments)
    }

    /** Removes one surrounding code fence, keeping the JSON inside it. */
    private fun stripFence(answer: String): String {
        var text = answer.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```")
            // Drop an optional language tag on the opening fence line.
            text = text.substringAfter('\n', text)
            if (text.endsWith("```")) text = text.removeSuffix("```")
        }
        return text.trim()
    }
}
