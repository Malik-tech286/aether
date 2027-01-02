package com.aether.app.engineeringlab.eval

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        val cost = CostModel.DEFAULT.estimate("claude-sonnet-4", 1_000_000, 1_000_000)
        assertNotNull(cost)
        assertEquals(18.0, cost!!, 0.001)
        assertNull(CostModel.DEFAULT.estimate("some-unknown-model", 10, 10))
        assertNull("no token counts means no estimate", CostModel.DEFAULT.estimate("claude-sonnet", null, 10))
        assertNull("a self-hosted model is unknown, not free", CostModel.DEFAULT.estimate("llama-3.3", 1_000_000, 1_000_000))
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
    fun `the same model id on two providers is kept apart`() {
        val first = ModelTarget("gpt-5", "OpenAI · gpt-5", "openai")
        val second = ModelTarget("gpt-5", "Gateway · gpt-5", "gateway")
        val attempts = listOf(
            Attempt(first, BenchmarkSuite.tasks[0], ok = true, text = goodAnswer, latencyMs = 100),
            Attempt(second, BenchmarkSuite.tasks[0], ok = false, error = "boom"),
        )
        val report = EvaluationReport(attempts, 0, 1)

        assertEquals(2, report.models.size)
        assertEquals(1, report.forModel(first).size)
        assertEquals(1, report.forModel(second).size)
        assertTrue(report.forModel(first).all { it.ok })
        assertTrue(report.forModel(second).all { !it.ok })
        assertEquals(2, Ranking.metrics(report).size)
        assertNotEquals(first.key, second.key)
    }

    @Test
    fun `cancelling the run propagates instead of becoming a failed model`() {
        val caller = object : ModelCaller {
            override suspend fun call(model: ModelTarget, prompt: String): CallOutcome =
                throw kotlinx.coroutines.CancellationException("page closed")
        }
        // runBlocking rethrows a cancellation that reaches its scope, so the whole call is wrapped.
        val thrown = try {
            runBlocking {
                EvaluationRunner(caller).run(listOf(ModelTarget("m", "M", "p")), BenchmarkSuite.tasks.take(2))
            }
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            cancelled
        }
        assertTrue("cancellation must not be swallowed, got $thrown", thrown != null)
    }

    @Test
    fun `model prices match the most specific entry`() {
        assertEquals(0.25, CostModel.DEFAULT.priceFor("gpt-5-mini")!!.inputPerMillion, 0.001)
        assertEquals(2.0, CostModel.DEFAULT.priceFor("gpt-5-mini")!!.outputPerMillion, 0.001)
        assertEquals(1.25, CostModel.DEFAULT.priceFor("gpt-5")!!.inputPerMillion, 0.001)
        assertEquals(0.4, CostModel.DEFAULT.priceFor("gpt-4.1-mini")!!.inputPerMillion, 0.001)
        assertEquals(2.0, CostModel.DEFAULT.priceFor("gpt-4.1")!!.inputPerMillion, 0.001)
        assertEquals("a mini model must never be priced as its parent", 1.6, CostModel.DEFAULT.priceFor("gpt-4.1-mini")!!.outputPerMillion, 0.001)
    }

    @Test
    fun `a locally hosted model has no price instead of a free one`() {
        assertNull("nothing here can prove local inference is free", CostModel.DEFAULT.priceFor("llama-3.3-70b"))
        assertNull(CostModel.DEFAULT.priceFor("qwen2.5-coder"))
        assertNull(CostModel.DEFAULT.estimate("llama-3.3", 1_000_000, 1_000_000))
    }

    @Test
    fun `an unknown price is charged at the median instead of dropped`() {
        val expensive = ModelMetrics(ModelTarget("a", "A", "p"), 5, 5, 50.0, 1_000.0, 1.0, 100, 100, 1.0)
        val unknownCost = ModelMetrics(ModelTarget("b", "B", "p"), 5, 5, 50.0, 1_000.0, 1.0, null, null, null)

        val ranked = Ranking.rank(listOf(expensive, unknownCost))
        val byModel = ranked.associateBy { it.metrics.model.key }

        assertEquals(2, ranked.size)
        assertTrue(ranked.all { it.score in 0.0..1.0 })
        // Dropping the component would divide the unknown-price model by a smaller denominator and
        // rank it above an identical priced model. It is charged the median price instead, so the
        // cost component exists for both and identical models score identically.
        assertTrue(byModel.getValue("p/b").components.containsKey("cost"))
        assertEquals(byModel.getValue("p/a").score, byModel.getValue("p/b").score, 1e-9)
    }

    @Test
    fun `an empty report ranks to nothing instead of crashing`() {
        assertTrue(Ranking.rank(emptyList()).isEmpty())
        val empty = EvaluationReport(emptyList(), 0, 10)
        assertTrue(Ranking.metrics(empty).isEmpty())
        assertEquals(10, empty.durationMillis)
    }

    @Test
    fun `a call that never answers is recorded as a failed attempt`() = runBlocking {
        val slow = object : ModelCaller {
            override suspend fun call(model: ModelTarget, prompt: String): CallOutcome {
                kotlinx.coroutines.delay(2_000)
                return CallOutcome(ok = true, text = "late", latencyMs = 2_000)
            }
        }
        val model = ModelTarget(id = "gpt-5.1-mini", label = "slow", providerId = "p")
        val report = EvaluationRunner(slow, callTimeoutMs = 60).run(listOf(model), listOf(task))

        assertEquals(1, report.attempts.size)
        assertFalse(report.attempts.first().ok)
        assertTrue(report.attempts.first().error.orEmpty().contains("No answer within"))
    }

    @Test
    fun `a model with no known price does not outrank a priced model`() {
        val priced = ModelTarget(id = "gpt-5.1-mini", label = "priced", providerId = "p")
        val unknown = ModelTarget(id = "mystery-local", label = "unknown price", providerId = "p")
        fun attempt(model: ModelTarget) = Attempt(
            model = model,
            task = task,
            ok = true,
            text = goodAnswer,
            latencyMs = 500,
            inputTokens = 1_000,
            outputTokens = 1_000,
        )
        val report = EvaluationReport(
            attempts = listOf(attempt(priced), attempt(unknown)),
            startedAtMillis = 0,
            finishedAtMillis = 1,
        )
        val ranked = Ranking.rank(Ranking.metrics(report))

        assertEquals(2, ranked.size)
        assertEquals(
            "an unknown price must not buy a ranking advantage",
            ranked[0].score,
            ranked[1].score,
            1e-9,
        )
    }

    @Test
    fun `malformed tool calls are rejected instead of guessed at`() {
        val bad = listOf(
            """{"name":"read_file","arguments":{}}}""",          // trailing brace
            """{"name":123,"arguments":{}}""",                    // name is not a string
            """{"name":"","arguments":{}}""",                     // empty name
            """{"arguments":{"path":"x"}}""",                     // no name
            """{"name":"read_file"}""",                           // no arguments
            """{"name":"read_file","arguments":"not json"}""",    // arguments string is not JSON
            """{"name":"read_file","arguments":[1,2]}""",         // arguments is not an object
            """["read_file"]""",                                  // root is not an object
            """{"name":"read_file","arguments":{"path":"x"}} extra""",
        )
        bad.forEach { answer ->
            assertNull("must be rejected: $answer", ToolCallParser.parse(answer))
        }
        assertEquals(
            "read_file",
            ToolCallParser.parse("""{"name":"read_file","arguments":{"path":"build.gradle.kts"}}""")?.name,
        )
        // A provider that sends the arguments as a JSON string is still accepted.
        assertEquals(
            """{"path":"x"}""",
            ToolCallParser.parse("""{"name":"read_file","arguments":"{\"path\":\"x\"}"}""")?.arguments,
        )
    }

    @Test
    fun `provider prices win over the model table`() {
        val gateway = CostModel(
            providerPrices = mapOf("openrouter" to mapOf("gpt-5.1" to ModelPrice(9.0, 9.0))),
        )
        assertEquals(9.0, gateway.priceFor("gpt-5.1", "openrouter")!!.inputPerMillion, 0.0)
        // The same model on its own provider keeps the published price.
        assertEquals(1.25, gateway.priceFor("gpt-5.1", "openai")!!.inputPerMillion, 0.0)
        // A provider with no table of its own falls back to the model table.
        assertEquals(1.25, gateway.priceFor("gpt-5.1", "custom-gateway")!!.inputPerMillion, 0.0)
    }

    @Test
    fun `a partial token count is not reported as a complete total`() {
        val model = ModelTarget("gpt-5.1-mini", "Priced", "openai")
        val withUsage = Attempt(model, task, ok = true, text = goodAnswer, inputTokens = 1_000, outputTokens = 500)
        val withoutUsage = Attempt(model, task, ok = true, text = goodAnswer)
        val report = EvaluationReport(listOf(withUsage, withoutUsage), 0, 1)
        val metrics = Ranking.metrics(report).single()

        assertEquals(1, metrics.usageAttempts)
        assertFalse("one of two calls reported usage", metrics.usageComplete)
        assertNull("a cost from a partial count is not the model's cost", metrics.estimatedCostUsd)

        val complete = Ranking.metrics(EvaluationReport(listOf(withUsage, withUsage), 0, 1)).single()
        assertTrue(complete.usageComplete)
        assertNotNull(complete.estimatedCostUsd)
    }
}
