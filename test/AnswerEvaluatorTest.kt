package moe.misakachan.chapssalddeok

import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.report.AnswerEvaluator
import moe.misakachan.chapssalddeok.domain.report.NcsCompetency
import moe.misakachan.chapssalddeok.domain.report.QaPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnswerEvaluatorTest {
    private val good = """
        평가 결과입니다.
        {"scores": {"communication": 80, "problem_solving": 70.4, "self_development": 150, "interpersonal": 60, "work_ethic": -5},
         "summary": " 전반적으로 구체적입니다. ", "strengths": ["경험이 구체적임", "", "a", "b", "c"], "improvements": ["수치가 부족함"]}
    """.trimIndent()

    private val pairs = listOf(QaPair("자기소개를 해 주세요.", "저는 서버 개발자입니다.", followUp = false))

    private fun build(vararg replies: String): Pair<AnswerEvaluator, FakeLlm> {
        val queue = replies.toMutableList()
        val llm = FakeLlm("exaone", reply = { queue.removeFirstOrNull() ?: queue.lastOrNull() ?: "" })
        return AnswerEvaluator(AiRouter(mapOf(AiTask.EVALUATION to listOf(llm)), null, RecordingQuota())) to llm
    }

    @Test
    fun `parses scores clamps them and trims lists`() {
        val result = assertNotNull(AnswerEvaluator.parse(good))
        assertEquals(80, result.scores[NcsCompetency.COMMUNICATION])
        assertEquals(70, result.scores[NcsCompetency.PROBLEM_SOLVING])
        assertEquals(100, result.scores[NcsCompetency.SELF_DEVELOPMENT])
        assertEquals(0, result.scores[NcsCompetency.WORK_ETHIC])
        assertEquals("전반적으로 구체적입니다.", result.summary)
        assertEquals(listOf("경험이 구체적임", "a", "b"), result.strengths)
        assertEquals(62, result.average)
    }

    @Test
    fun `rejects replies that miss a score or the summary`() {
        assertNull(AnswerEvaluator.parse("not json"))
        assertNull(AnswerEvaluator.parse("""{"scores": {"communication": 80}, "summary": "x"}"""))
        assertNull(AnswerEvaluator.parse("""{"scores": {"communication": 1, "problem_solving": 1, "self_development": 1, "interpersonal": 1, "work_ethic": 1}}"""))
    }

    @Test
    fun `asks again once when the first reply is malformed`() = runBlocking<Unit> {
        val (evaluator, llm) = build("sorry", good)
        assertNotNull(evaluator.evaluate("백엔드", pairs))
        assertEquals(2, llm.calls.size)
        val (stubborn, stubbornLlm) = build("sorry")
        assertNull(stubborn.evaluate("백엔드", pairs))
        assertEquals(2, stubbornLlm.calls.size)
    }

    @Test
    fun `prompt carries the rubric and the answers`() = runBlocking<Unit> {
        val (evaluator, llm) = build(good)
        evaluator.evaluate("백엔드", pairs)
        val prompt = llm.calls.single()
        assertTrue(NcsCompetency.entries.all { prompt[0].content.contains(it.key) })
        assertTrue(prompt[1].content.contains("저는 서버 개발자입니다."))
        assertTrue(prompt[1].content.contains("백엔드"))
    }

    @Test
    fun `no answers means nothing to evaluate and unavailable providers surface`() = runBlocking<Unit> {
        val (evaluator, llm) = build(good)
        assertNull(evaluator.evaluate(null, emptyList()))
        assertEquals(0, llm.calls.size)
        val down = AnswerEvaluator(AiRouter(mapOf(AiTask.EVALUATION to emptyList()), null, RecordingQuota()))
        assertFailsWith<AiUnavailableException> { down.evaluate(null, pairs) }
    }
}
