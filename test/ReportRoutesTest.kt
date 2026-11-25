package moe.misakachan.chapssalddeok

import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.Wav
import moe.misakachan.chapssalddeok.domain.interview.InterviewStatus
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

class ReportRoutesTest {
    private val evaluationJson = """
        {"scores": {"communication": 80, "problem_solving": 80, "self_development": 80, "interpersonal": 80, "work_ethic": 80},
         "summary": "구체적인 경험이 잘 드러났습니다.", "strengths": ["역할이 분명함"], "improvements": ["수치를 더 말해 보세요"],
         "nextGoal": "결과를 수치로 말해 보기",
         "questions": [{"n": 1, "rating": "good", "strength": "맡은 역할이 분명해요.", "improvement": "성과를 수치로 덧붙여 보세요."}]}
    """.trimIndent()

    private class Harness(val db: Database, val evaluator: FakeLlm)

    private fun ApplicationTestBuilder.setup(evaluatorFails: Boolean = false): Harness {
        val db = Database.connect(migratedDataSource())
        val evaluator = FakeLlm("exaone", reply = { evaluationJson }, fail = evaluatorFails)
        val followUp = FakeLlm("groq", reply = { """{"followUp":null}""" })
        val router = AiRouter(
            mapOf(AiTask.EVALUATION to listOf(evaluator), AiTask.FOLLOW_UP to listOf(followUp)),
            FakeStt(text = "저는 프로젝트에서 서버를 맡아 개발했습니다"),
            RecordingQuota(),
        )
        application {
            installErrorHandling()
            install(ContentNegotiation) { json() }
            install(WebSockets)
            install(Authentication) { firebase(PROJECT, testJwks) }
            configureRoutes(testServices(db, router = router), FIREBASE_AUTH)
        }
        return Harness(db, evaluator)
    }

    private suspend fun Harness.interview(uid: String = "alice", finished: Boolean = true, answered: Boolean = true): String {
        val userId = ExposedUserStore(db).upsertByFirebaseUid(uid, null, null).id
        val sessions = ExposedInterviewSessionStore(db)
        val questions = ExposedInterviewQuestionStore(db)
        val session = sessions.create(userId, jobRole = "백엔드")
        questions.addBase(session.id, listOf("자기소개를 해 주세요."))
        if (answered) questions.saveAnswer(questions.list(session.id).single().id, "저는 프로젝트에서 서버를 맡아 개발했습니다", 10_000)
        if (finished) sessions.updateStatus(session.id, InterviewStatus.FINISHED)
        return session.id
    }

    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    private suspend fun ApplicationTestBuilder.createReport(id: String, uid: String = "alice", query: String = "") =
        client.post("/api/v1/interviews/$id/report$query") { bearerAuth(token(uid)) }

    private suspend fun ApplicationTestBuilder.getReport(id: String, uid: String = "alice") =
        client.get("/api/v1/interviews/$id/report") { bearerAuth(token(uid)) }

    @Test
    fun `creates a report from a finished interview and returns the same one afterwards`() = testApplication {
        val h = setup()
        val id = h.interview()
        assertEquals(HttpStatusCode.NotFound, getReport(id).status)

        val created = createReport(id)
        assertEquals(HttpStatusCode.Created, created.status)
        val body = created.obj()
        assertEquals("PASS", body.str("verdict"))
        assertEquals("찹쌀떡", body.str("verdictLabel"))
        assertEquals("true", body.str("contentEvaluated"))
        assertEquals("구체적인 경험이 잘 드러났습니다.", body.str("summary"))
        val metrics = body["metrics"]!!.jsonObject
        assertEquals(80.0, metrics["ncs_communication"]!!.jsonObject["value"]!!.jsonPrimitive.double)
        assertEquals(80.0, metrics["score_content"]!!.jsonObject["value"]!!.jsonPrimitive.double)
        assertTrue("speech_rate_spm" in metrics)
        assertFalse("posture_ratio" in metrics, "no device metrics were reported")
        assertEquals("결과를 수치로 말해 보기", body.str("nextGoal"))
        val question = body["questions"]!!.jsonArray.single().jsonObject
        assertEquals("자기소개를 해 주세요.", question.str("question"))
        assertEquals("저는 프로젝트에서 서버를 맡아 개발했습니다", question.str("answer"))
        assertEquals(1, question["number"]!!.jsonPrimitive.int)
        assertEquals(0, question["depth"]!!.jsonPrimitive.int)
        assertEquals("GOOD", question.str("rating"))
        assertEquals("좋아요", question.str("ratingLabel"))
        assertEquals("맡은 역할이 분명해요.", question.str("strength"))
        assertEquals("성과를 수치로 덧붙여 보세요.", question.str("improvement"))

        val again = createReport(id)
        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(body.str("id"), again.obj().str("id"))
        assertEquals(1, h.evaluator.calls.size, "the model is not asked twice")
        val fetched = getReport(id).obj()
        assertEquals(body.str("id"), fetched.str("id"))
        assertEquals(body["questions"], fetched["questions"], "stored feedback comes back on GET")
    }

    @Test
    fun `rejects reports for unfinished, empty or foreign interviews`() = testApplication {
        val h = setup()
        assertEquals(HttpStatusCode.NotFound, createReport("nope").status)
        assertEquals("not_finished", createReport(h.interview(finished = false)).obj().str("code"))
        val empty = createReport(h.interview(answered = false))
        assertEquals(HttpStatusCode.UnprocessableEntity, empty.status)
        assertEquals("no_answers", empty.obj().str("code"))

        val mine = h.interview()
        assertEquals(HttpStatusCode.NotFound, createReport(mine, uid = "mallory").status)
        assertEquals(HttpStatusCode.NotFound, getReport(mine, uid = "mallory").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/interviews/$mine/report").status)
    }

    @Test
    fun `evaluation outage returns 503 unless a partial report is requested`() = testApplication {
        val h = setup(evaluatorFails = true)
        val id = h.interview()
        val down = createReport(id)
        assertEquals(HttpStatusCode.ServiceUnavailable, down.status)
        assertEquals("ai_unavailable", down.obj().str("code"))
        assertEquals(HttpStatusCode.NotFound, getReport(id).status, "a failed attempt leaves nothing behind")

        val partial = createReport(id, query = "?partial=true")
        assertEquals(HttpStatusCode.Created, partial.status)
        val body = partial.obj()
        assertEquals("false", body.str("contentEvaluated"))
        assertFalse("score_content" in body["metrics"]!!.jsonObject)
        assertTrue(body.str("summary").contains("내용 평가 없이"))
    }

    @Test
    fun `history lists my interviews newest first with scores`() = testApplication {
        val h = setup()
        val first = h.interview()
        Thread.sleep(5)
        val second = h.interview()
        h.interview(uid = "bob")
        createReport(first)

        val history = client.get("/api/v1/interviews") { bearerAuth(token("alice")) }
        assertEquals(HttpStatusCode.OK, history.status)
        val items: JsonArray = Json.parseToJsonElement(history.bodyAsText()).jsonArray
        assertEquals(listOf(second, first), items.map { it.jsonObject.str("sessionId") })
        assertEquals(JsonNull, items[0].jsonObject["verdict"], "no report yet")
        assertEquals("PASS", items[1].jsonObject.str("verdict"))
        assertNotNull(items[1].jsonObject["overallScore"]!!.jsonPrimitive.int)
        assertEquals(80.0, items[1].jsonObject["metrics"]!!.jsonObject["ncs_communication"]!!.jsonPrimitive.double)

        val limited = client.get("/api/v1/interviews?limit=1") { bearerAuth(token("alice")) }
        assertEquals(1, Json.parseToJsonElement(limited.bodyAsText()).jsonArray.size)
    }

    @Test
    fun `device metrics sent over the socket end up in the report`() = testApplication {
        val h = setup()
        val id = runBlocking {
            val userId = ExposedUserStore(h.db).upsertByFirebaseUid("alice", null, null).id
            val session = ExposedInterviewSessionStore(h.db).create(userId)
            ExposedInterviewQuestionStore(h.db).addBase(session.id, listOf("자기소개를 해 주세요."))
            session.id
        }
        val ws = createClient { install(ClientWebSockets) }
        ws.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            fun JsonObject.type() = str("type")
            suspend fun next() = Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject
            val question = next()
            val qid = question.str("questionId")
            send(Frame.Text("""{"type":"metrics","questionId":"$qid","posture":0.9,"gazeFrontRatio":0.5}"""))
            send(Frame.Text("""{"type":"metrics","questionId":"someone-elses","posture":0.0}"""))
            send(Frame.Text("""{"type":"answer.start","questionId":"$qid"}"""))
            repeat(4) { send(Frame.Binary(true, ByteArray(Wav.BYTES_PER_SECOND / 2))) }
            send(Frame.Text("""{"type":"answer.end","questionId":"$qid","durationMs":10000}"""))
            assertEquals("transcript", next().type())
            assertEquals("finished", next().type())
        }

        val body = createReport(id).obj()
        val metrics = body["metrics"]!!.jsonObject
        assertEquals(0.9, metrics["posture_ratio"]!!.jsonObject["value"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(0.5, metrics["gaze_front_ratio"]!!.jsonObject["value"]!!.jsonPrimitive.double, 0.0001)
        assertTrue("score_nonverbal" in metrics)
    }
}
