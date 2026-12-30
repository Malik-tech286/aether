package com.aether.app.engineeringlab.eval

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvaluationLabTest {

    private val task = BenchmarkSuite.tasks.first { it.id == "kotlin-parse" }

    private val goodAnswer = """
        fun parsePort(raw: String): Int? {
            val value = raw.toIntOrNull() ?: return null
            return if (value in 1..65535) value else null
        }
    """.trimIndent()

    @Test
    fun `an answer with every required signal scores high`() {
        val score = CodeScorer.score(task, goodAnswer)
        assertTrue("expected a high score, got ${score.total}", score.total >= 70)
        assertTrue(score.parts.getValue("required signals") > 0)
        assertEquals(10, score.parts["no placeholders"])
    }

    @Test
    fun `a forbidden construct costs points`() {
        val withForceUnwrap = goodAnswer.replace("?: return null", "!!")
        val clean = CodeScorer.score(task, goodAnswer).total
        val unsafe = CodeScorer.score(task, withForceUnwrap).total
        assertTrue("!! must lower the score", unsafe < clean)
    }

    @Test
    fun `placeholders and hedging are penalised`() {
        val todo = CodeScorer.score(task, goodAnswer + "\n// TODO: finish this")
        assertTrue(todo.parts.getValue("no placeholders") < 0)

        val hedged = CodeScorer.score(task, "As an AI, I cannot write code.")
        assertTrue(hedged.parts.getValue("answers the question") < 0)
    }

    @Test
    fun `an empty answer scores nothing`() {
        assertEquals(QualityScore.EMPTY, CodeScorer.score(task, "   "))
    }

    @Test
    fun `a tool call is parsed from plain or fenced json`() {
        val plain = """{"name":"read_file","arguments":{"path":"build.gradle.kts"}}"""
        val fenced = "```json\n$plain\n```"

        assertEquals("read_file", ToolCallParser.parse(plain)?.name)
        assertEquals("read_file", ToolCallParser.parse(fenced)?.name)
        assertNull("no arguments object means no valid call", ToolCallParser.parse("""{"name":"read_file"}"""))
        assertNull(ToolCallParser.parse("I would call read_file."))
        assertTrue(CodeScorer.toolCallValid(plain))
        assertFalse(CodeScorer.toolCallValid("read_file(build.gradle.kts)"))
    }

    @Test
    fun `cost is computed only when the price and the tokens are known`() {
        val cost = CostModel.estimate("claude-sonnet-4", 1_000_000, 1_000_000)
        assertNotNull(cost)
        assertEquals(18.0, cost!!, 0.001)
        assertNull(CostModel.estimate("some-unknown-model", 10, 10))
        assertNull("no token counts means no estimate", CostModel.estimate("claude-sonnet", null, 10))
        assertEquals(0.0, CostModel.estimate("llama-3.3", 1_000_000, 1_000_000)!!, 0.0001)
    }

    @Test
    fun `the runner records a failed model instead of aborting the run`() = runBlocking {
        val caller = object : ModelCaller {
            override suspend fun call(model: ModelTarget, prompt: String): CallOutcome =
                if (model.id == "broken") CallOutcome(ok = false, error = "timeout")
                else CallOutcome(ok = true, text = goodAnswer, latencyMs = 900, inputTokens = 100, outputTokens = 50)
        }
        val models = listOf(ModelTarget("good", "Good"), ModelTarget("broken", "Broken"))
        val progress = ArrayList<Pair<Int, Int>>()

        val report = EvaluationRunner(caller).run(models, BenchmarkSuite.tasks, { done, total -> progress += done to total })

        assertEquals(models.size * BenchmarkSuite.tasks.size, report.attempts.size)
        assertEquals(BenchmarkSuite.tasks.size, report.forModel(models[1]).count { !it.ok })
        assertEquals(report.attempts.size to report.attempts.size, progress.last())
        assertTrue(report.attempts.filter { it.model.id == "broken" }.all { it.error == "timeout" })
    }

    @Test
    fun `ranking puts the better model first and is deterministic`() = runBlocking {
        val caller = object : ModelCaller {
            override suspend fun call(model: ModelTarget, prompt: String): CallOutcome = when (model.id) {
                "strong" -> CallOutcome(ok = true, text = goodAnswer, latencyMs = 500, inputTokens = 100, outputTokens = 40)
                "weak" -> CallOutcome(ok = true, text = "TODO", latencyMs = 5_000, inputTokens = 100, outputTokens = 40)
                else -> CallOutcome(ok = false, error = "boom")
            }
        }
        val models = listOf(
            ModelTarget("strong", "Strong", "p"),
            ModelTarget("weak", "Weak", "p"),
            ModelTarget("dead", "Dead", "p"),
        )
        val report = EvaluationRunner(caller).run(models, BenchmarkSuite.tasks)
        val ranked = Ranking.rank(Ranking.metrics(report))

        assertEquals("strong", ranked.first().metrics.model.id)
        assertEquals("dead", ranked.last().metrics.model.id)
        assertEquals(ranked.map { it.metrics.model.id }, Ranking.rank(Ranking.metrics(report)).map { it.metrics.model.id })
        assertTrue("quality carries the most weight", ranked.first().components.getValue("quality") > 0.2)
    }

    @Test
    fun `a missing cost estimate does not zero a model's score`() {
        val metrics = listOf(
            ModelMetrics(ModelTarget("a", "A"), 5, 5, 80.0, 1_000.0, 1.0, null, null, null),
            ModelMetrics(ModelTarget("b", "B"), 5, 5, 80.0, 1_000.0, 1.0, 100, 100, null),
        )
        val ranked = Ranking.rank(metrics)
        assertEquals(2, ranked.size)
        assertTrue(ranked.all { it.score > 0.0 })
        assertFalse(ranked.first().components.containsKey("cost"))
    }

    @Test
    fun `the built-in suite is well formed`() {
        assertTrue(BenchmarkSuite.tasks.size >= 5)
        assertEquals(BenchmarkSuite.tasks.size, BenchmarkSuite.tasks.map { it.id }.distinct().size)
        BenchmarkSuite.tasks.forEach { task ->
            assertTrue("${task.id} needs a required signal", task.required.isNotEmpty())
            assertTrue("${task.id} needs a prompt", task.prompt.isNotBlank())
        }
    }

    @Test
    fun `an empty report ranks to nothing instead of crashing`() {
        assertTrue(Ranking.rank(emptyList()).isEmpty())
        val empty = EvaluationReport(emptyList(), 0, 10)
        assertTrue(Ranking.metrics(empty).isEmpty())
        assertEquals(10, empty.durationMillis)
    }
}
