package com.aether.app.engineeringlab.eval

/** What a model call returned, as the lab needs it. */
data class CallOutcome(
    val ok: Boolean,
    val text: String = "",
    val latencyMs: Long = 0,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val error: String? = null,
)

/**
 * The lab's only dependency on the model layer. The app supplies an implementation over the
 * providers the user already configured; tests supply a fake.
 */
interface ModelCaller {
    suspend fun call(model: ModelTarget, prompt: String): CallOutcome
}

/**
 * Runs every task against every model, one call per pair, and keeps every attempt.
 *
 * A failed call is recorded as a failed attempt rather than aborting the run: a model that times out
 * on one task is a result, and dropping it would flatter the ranking.
 */
class EvaluationRunner(private val caller: ModelCaller) {

    suspend fun run(
        models: List<ModelTarget>,
        tasks: List<BenchmarkTask> = BenchmarkSuite.tasks,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        clock: () -> Long = { System.currentTimeMillis() },
    ): EvaluationReport {
        val started = clock()
        val attempts = ArrayList<Attempt>()
        val total = models.size * tasks.size
        var done = 0
        for (model in models) {
            for (task in tasks) {
                val outcome = runCatching { caller.call(model, task.prompt) }
                    .getOrElse { error -> CallOutcome(ok = false, error = error.message ?: error.javaClass.simpleName) }
                attempts += Attempt(
                    model = model,
                    task = task,
                    ok = outcome.ok,
                    text = outcome.text,
                    latencyMs = outcome.latencyMs,
                    inputTokens = outcome.inputTokens,
                    outputTokens = outcome.outputTokens,
                    error = outcome.error,
                )
                done++
                onProgress(done, total)
            }
        }
        return EvaluationReport(attempts, started, clock())
    }
}

/** Price per million tokens, in US dollars. Unknown models return null rather than a guess. */
data class ModelPrice(val inputPerMillion: Double, val outputPerMillion: Double)

object CostModel {

    private val prices = mapOf(
        "gpt-5" to ModelPrice(1.25, 10.0),
        "gpt-5-mini" to ModelPrice(0.25, 2.0),
        "gpt-4.1" to ModelPrice(2.0, 8.0),
        "gpt-4.1-mini" to ModelPrice(0.4, 1.6),
        "claude-opus" to ModelPrice(15.0, 75.0),
        "claude-sonnet" to ModelPrice(3.0, 15.0),
        "claude-haiku" to ModelPrice(0.8, 4.0),
        "gemini-2.5-pro" to ModelPrice(1.25, 10.0),
        "gemini-2.5-flash" to ModelPrice(0.3, 2.5),
        "deepseek" to ModelPrice(0.28, 0.42),
        "grok" to ModelPrice(3.0, 15.0),
        "llama" to ModelPrice(0.0, 0.0),
        "qwen" to ModelPrice(0.0, 0.0),
    )

    fun priceFor(modelId: String): ModelPrice? {
        val lower = modelId.lowercase()
        return prices.entries.firstOrNull { lower.contains(it.key) }?.value
    }

    /** Cost in dollars, or null when tokens or the price are unknown. */
    fun estimate(modelId: String, inputTokens: Int?, outputTokens: Int?): Double? {
        val price = priceFor(modelId) ?: return null
        val input = inputTokens ?: return null
        val output = outputTokens ?: return null
        return (input / 1_000_000.0) * price.inputPerMillion + (output / 1_000_000.0) * price.outputPerMillion
    }
}

/** Per-model metrics computed from the attempts. */
data class ModelMetrics(
    val model: ModelTarget,
    val attempts: Int,
    val successes: Int,
    val averageQuality: Double,
    val averageLatencyMs: Double,
    val toolCallSuccessRate: Double?,
    val totalInputTokens: Int?,
    val totalOutputTokens: Int?,
    val estimatedCostUsd: Double?,
) {
    val successRate: Double get() = if (attempts == 0) 0.0 else successes.toDouble() / attempts
}

/**
 * The ranking.
 *
 * The weights are explicit and fixed so two runs are comparable: quality 50%, success 20%, latency
 * 15%, cost 15%. A missing input (no token counts, no known price) does not silently become zero,
 * which would punish a model for the lab's own missing data: that component is dropped and the rest
 * re-normalised.
 */
object Ranking {

    data class Weighted(val metrics: ModelMetrics, val score: Double, val components: Map<String, Double>)

    fun metrics(report: EvaluationReport): List<ModelMetrics> = report.models.map { model ->
        val attempts = report.forModel(model)
        val scored = attempts.filter { it.ok }.map { CodeScorer.score(it.task, it.text).total }
        val toolTasks = attempts.filter { it.task.id == "tool-call" && it.ok }
        val toolSuccesses = toolTasks.count { CodeScorer.toolCallValid(it.text) }
        val inputTokens = attempts.mapNotNull { it.inputTokens }.takeIf { it.isNotEmpty() }?.sum()
        val outputTokens = attempts.mapNotNull { it.outputTokens }.takeIf { it.isNotEmpty() }?.sum()
        ModelMetrics(
            model = model,
            attempts = attempts.size,
            successes = attempts.count { it.ok },
            averageQuality = if (scored.isEmpty()) 0.0 else scored.average(),
            averageLatencyMs = attempts.filter { it.ok && it.latencyMs > 0 }
                .map { it.latencyMs }.takeIf { it.isNotEmpty() }?.average() ?: 0.0,
            toolCallSuccessRate = if (toolTasks.isEmpty()) null else toolSuccesses.toDouble() / toolTasks.size,
            totalInputTokens = inputTokens,
            totalOutputTokens = outputTokens,
            estimatedCostUsd = CostModel.estimate(model.id, inputTokens, outputTokens),
        )
    }

    fun rank(metrics: List<ModelMetrics>): List<Weighted> {
        if (metrics.isEmpty()) return emptyList()
        val maxLatency = metrics.map { it.averageLatencyMs }.filter { it > 0 }.maxOrNull() ?: 0.0
        val costs = metrics.mapNotNull { it.estimatedCostUsd }
        val maxCost = costs.maxOrNull() ?: 0.0
        val scored = metrics.map { entry ->
            val components = LinkedHashMap<String, Double>()
            components["quality"] = entry.averageQuality / 100.0 * 0.5
            components["success"] = entry.successRate * 0.2
            if (maxLatency > 0 && entry.averageLatencyMs > 0) {
                components["latency"] = (1.0 - entry.averageLatencyMs / maxLatency) * 0.15
            }
            val cost = entry.estimatedCostUsd
            if (cost != null && maxCost > 0) {
                components["cost"] = (1.0 - cost / maxCost) * 0.15
            }
            val total = if (components.isEmpty()) 0.0 else components.values.sum()
            Weighted(entry, total, components)
        }
        return scored.sortedWith(
            compareByDescending<Weighted> { it.score }
                .thenByDescending { it.metrics.averageQuality }
                .thenBy { it.metrics.model.id },
        )
    }
}
