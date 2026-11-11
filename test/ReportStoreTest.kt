package moe.misakachan.chapssalddeok

import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.data.report.ExposedClientMetricsStore
import moe.misakachan.chapssalddeok.data.report.ExposedReportStore
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import moe.misakachan.chapssalddeok.domain.report.NewReport
import moe.misakachan.chapssalddeok.domain.report.ReportMetric
import moe.misakachan.chapssalddeok.domain.report.Verdict
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReportStoreTest {
    private class Fixture {
        val db = Database.connect(migratedDataSource())
        val users = ExposedUserStore(db)
        val sessions = ExposedInterviewSessionStore(db)
        val questions = ExposedInterviewQuestionStore(db)
        val reports = ExposedReportStore(db)
        val clientMetrics = ExposedClientMetricsStore(db)
    }

    private fun report(sessionId: String, score: Int = 80) = NewReport(
        sessionId, Verdict.PASS, score, "총평", listOf("강점1"), listOf("개선1", "개선2"),
        mapOf("speech_rate_spm" to ReportMetric(310.5, "spm"), "ncs_communication" to ReportMetric(75.0, "score")),
    )

    @Test
    fun `answers come back in question order with their text`() = runBlocking<Unit> {
        val f = Fixture()
        val user = f.users.upsertByFirebaseUid("u1", null, null)
        val session = f.sessions.create(user.id)
        f.questions.addBase(session.id, listOf("Q1", "Q2", "Q3"))
        val all = f.questions.list(session.id)
        f.questions.saveAnswer(all[1].id, "두 번째 답", 5_000)
        val followUp = f.questions.addFollowUp(session.id, all[0], "꼬리질문")
        f.questions.saveAnswer(all[0].id, "첫 번째 답", null)
        f.questions.saveAnswer(followUp.id, "꼬리 답", 3_000)

        val answers = f.questions.answers(session.id)
        assertEquals(listOf("첫 번째 답", "꼬리 답", "두 번째 답"), answers.map { it.transcript })
        assertEquals(listOf(0, 1, 0), answers.map { it.depth })
        assertEquals("꼬리질문", answers[1].question)
        assertNull(answers[0].durationMs)
    }

    @Test
    fun `client metrics average per session and keep earlier values when a field is missing`() = runBlocking<Unit> {
        val f = Fixture()
        val user = f.users.upsertByFirebaseUid("u1", null, null)
        val session = f.sessions.create(user.id)
        f.questions.addBase(session.id, listOf("Q1", "Q2"))
        val (q1, q2) = f.questions.list(session.id)

        assertNull(f.clientMetrics.averageFor(session.id).posture)
        f.clientMetrics.save(q1.id, posture = 0.8, gazeFrontRatio = null)
        f.clientMetrics.save(q1.id, posture = null, gazeFrontRatio = 0.5)
        f.clientMetrics.save(q2.id, posture = 0.6, gazeFrontRatio = 1.7)

        val average = f.clientMetrics.averageFor(session.id)
        assertEquals(0.7, assertNotNull(average.posture), 0.0001)
        assertEquals(0.75, assertNotNull(average.gazeFrontRatio), 0.0001, "values are clamped to 1.0 before averaging")
    }

    @Test
    fun `saves a report once per session and reads it back`() = runBlocking<Unit> {
        val f = Fixture()
        val user = f.users.upsertByFirebaseUid("u1", null, null)
        val session = f.sessions.create(user.id)
        assertNull(f.reports.find(session.id))

        val saved = f.reports.save(report(session.id))
        assertEquals(80, saved.overallScore)
        assertEquals(listOf("개선1", "개선2"), saved.improvements)
        assertEquals(310.5, saved.metrics.getValue("speech_rate_spm").value)
        assertEquals("spm", saved.metrics.getValue("speech_rate_spm").unit)

        val again = f.reports.save(report(session.id, score = 10))
        assertEquals(saved.id, again.id, "the first report wins")
        assertEquals(80, f.reports.find(session.id)?.overallScore)
    }

    @Test
    fun `history lists only the user's sessions newest first with report scores`() = runBlocking<Unit> {
        val f = Fixture()
        val me = f.users.upsertByFirebaseUid("me", null, null)
        val other = f.users.upsertByFirebaseUid("other", null, null)
        val first = f.sessions.create(me.id, jobRole = "백엔드")
        Thread.sleep(5)
        val second = f.sessions.create(me.id)
        f.sessions.create(other.id)
        f.reports.save(report(first.id, score = 72))

        val history = f.reports.history(me.id, limit = 10)
        assertEquals(listOf(second.id, first.id), history.map { it.sessionId })
        assertNull(history[0].overallScore)
        assertEquals(72, history[1].overallScore)
        assertEquals(Verdict.PASS, history[1].verdict)
        assertEquals(75.0, history[1].metrics["ncs_communication"])
        assertEquals("백엔드", history[1].jobRole)
        assertEquals(1, f.reports.history(me.id, limit = 1).size)
    }
}
