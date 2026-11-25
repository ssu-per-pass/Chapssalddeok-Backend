package moe.misakachan.chapssalddeok

import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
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
import kotlinx.serialization.json.JsonObject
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
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionLimiter
import moe.misakachan.chapssalddeok.domain.interview.InterviewStatus
import moe.misakachan.chapssalddeok.transport.InterviewSocketConfig
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

private class Harness(
    val db: Database,
    val stt: FakeStt,
    val llm: FakeLlm,
)

class InterviewSocketTest {
    private val followUpJson = """{"followUp":"그때 어떤 선택을 했는지 더 자세히 말씀해 주시겠어요?"}"""
    private val noFollowUp = """{"followUp":null}"""

    private fun ApplicationTestBuilder.setup(
        stt: FakeStt = FakeStt(text = "저는 프로젝트에서 서버를 맡아 개발했습니다"),
        replies: List<String> = listOf(followUpJson),
        llmFails: Boolean = false,
        config: InterviewSocketConfig = InterviewSocketConfig(),
        limiter: InterviewSessionLimiter = InterviewSessionLimiter(),
        followUpDelayMs: Long = 0,
    ): Harness {
        val ds = migratedDataSource()
        val db = Database.connect(ds)
        var n = 0
        val llm = FakeLlm("groq", reply = {
            if (followUpDelayMs > 0) Thread.sleep(followUpDelayMs)
            replies.getOrElse(n++) { noFollowUp }
        }, fail = llmFails)
        val router = AiRouter(mapOf(AiTask.FOLLOW_UP to listOf(llm)), stt, RecordingQuota())
        application {
            installErrorHandling()
            install(ContentNegotiation) { json() }
            install(WebSockets)
            install(Authentication) { firebase(PROJECT, testJwks) }
            configureRoutes(testServices(db, router = router, socketConfig = config, sessionLimiter = limiter), FIREBASE_AUTH)
        }
        return Harness(db, stt, llm)
    }

    /** alice 소유의 세션과 기본 질문을 만든다. */
    private suspend fun Harness.session(uid: String = "alice", questions: List<String> = listOf("자기소개를 해 주세요.", "프로젝트 경험을 말해 주세요.")): String {
        val userId = ExposedUserStore(db).upsertByFirebaseUid(uid, null, null).id
        val session = ExposedInterviewSessionStore(db).create(userId)
        ExposedInterviewQuestionStore(db).addBase(session.id, questions)
        return session.id
    }

    private suspend fun DefaultClientWebSocketSession.event(): JsonObject =
        Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject

    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    private suspend fun DefaultClientWebSocketSession.answer(questionId: String, seconds: Int = 2) {
        send(Frame.Text("""{"type":"answer.start","questionId":"$questionId"}"""))
        val chunk = ByteArray(Wav.BYTES_PER_SECOND / 2)
        repeat(seconds * 2) { send(Frame.Binary(true, chunk)) }
        send(Frame.Text("""{"type":"answer.end","questionId":"$questionId"}"""))
    }

    private fun ApplicationTestBuilder.ws() = createClient { install(ClientWebSockets) }

    @Test
    fun `runs a whole interview with a follow-up and finishes`() = testApplication {
        val h = setup()
        val id = h.session()
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            val q1 = event()
            assertEquals("question", q1.str("type"))
            assertEquals("1", q1.str("number"))
            assertEquals("2", q1.str("total"))
            answer(q1.str("questionId"))
            val transcript = event()
            assertEquals("transcript", transcript.str("type"))
            assertTrue("서버를 맡아" in transcript.str("text"))

            val followUp = event()
            assertEquals("question", followUp.str("type"))
            assertEquals("1", followUp.str("depth"))
            assertEquals("1", followUp.str("number"), "a follow-up keeps the number of its base question")
            answer(followUp.str("questionId"))
            assertEquals("transcript", event().str("type"))

            val q2 = event()
            assertEquals("2", q2.str("number"))
            assertEquals("0", q2.str("depth"))
            answer(q2.str("questionId"))
            assertEquals("transcript", event().str("type"))
            assertEquals("finished", event().str("type"))
        }
        val questions = ExposedInterviewQuestionStore(h.db).list(id)
        assertEquals(listOf(10, 11, 20), questions.map { it.seq })
        assertTrue(questions.all { it.answered })
        val session = ExposedInterviewSessionStore(h.db).find(ExposedUserStore(h.db).upsertByFirebaseUid("alice", null, null).id, id)
        assertEquals(InterviewStatus.FINISHED, session?.status)
        assertTrue(h.llm.calls.isNotEmpty(), "the model is asked for follow-ups")
    }

    @Test
    fun `sends a filler while the follow-up is being prepared`() = testApplication {
        val h = setup(config = InterviewSocketConfig(fillerDelayMs = 1), followUpDelayMs = 300, replies = listOf(noFollowUp))
        val id = h.session(questions = listOf("질문 하나입니다."))
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            answer(event().str("questionId"))
            assertEquals("transcript", event().str("type"))
            assertEquals("filler", event().str("type"))
            assertEquals("finished", event().str("type"))
        }
    }

    @Test
    fun `degrades when follow-up providers are unavailable and keeps going`() = testApplication {
        val h = setup(llmFails = true)
        val id = h.session()
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            answer(event().str("questionId"))
            assertEquals("transcript", event().str("type"))
            val degraded = event()
            assertEquals("degraded", degraded.str("type"))
            val q2 = event()
            assertEquals("question", q2.str("type"))
            assertEquals("2", q2.str("number"))
            answer(q2.str("questionId"))
            assertEquals("transcript", event().str("type"))
            assertEquals("finished", event().str("type"))
        }
    }

    @Test
    fun `stt outage lets the candidate answer again`() = testApplication {
        val h = setup(stt = FakeStt(fail = true))
        val id = h.session()
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            val q1 = event()
            answer(q1.str("questionId"))
            assertEquals("stt_unavailable", event().str("code"))
            // 같은 질문에 다시 답할 수 있다.
            answer(q1.str("questionId"))
            assertEquals("stt_unavailable", event().str("code"))
        }
        assertTrue(ExposedInterviewQuestionStore(h.db).list(id).none { it.answered })
    }

    @Test
    fun `rejects wrong question ids empty recordings and unknown messages`() = testApplication {
        val h = setup()
        val id = h.session()
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            val q1 = event()
            send(Frame.Text("""{"type":"answer.start","questionId":"not-current"}"""))
            assertEquals("wrong_question", event().str("code"))
            send(Frame.Text("""{"type":"answer.end","questionId":"${q1.str("questionId")}"}"""))
            assertEquals("wrong_question", event().str("code"))
            send(Frame.Text("""{"type":"dance"}"""))
            assertEquals("bad_event", event().str("code"))
            send(Frame.Text("""{"type":"answer.start","questionId":"${q1.str("questionId")}"}"""))
            send(Frame.Binary(true, ByteArray(100)))
            send(Frame.Text("""{"type":"answer.end","questionId":"${q1.str("questionId")}"}"""))
            assertEquals("answer_empty", event().str("code"))
            send(Frame.Text("""{"type":"metrics","questionId":"${q1.str("questionId")}","posture":0.8,"gazeFrontRatio":0.7}"""))
            send(Frame.Text("""{"type":"finish"}"""))
            assertEquals("finished", event().str("type"))
        }
    }

    @Test
    fun `caps the answer length`() = testApplication {
        val h = setup(config = InterviewSocketConfig(maxAnswerSeconds = 1))
        val id = h.session(questions = listOf("질문 하나입니다."))
        ws().webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            val q = event()
            answer(q.str("questionId"), seconds = 3)
            assertEquals("answer_too_long", event().str("code"))
            assertEquals("transcript", event().str("type"))
        }
    }

    @Test
    fun `reconnecting resumes at the current question and finished sessions say so`() = testApplication {
        val h = setup(replies = listOf(noFollowUp, noFollowUp))
        val id = h.session()
        val client = ws()
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            answer(event().str("questionId"))
            assertEquals("transcript", event().str("type"))
            assertEquals("2", event().str("number"))
        }
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            val resumed = event()
            assertEquals("question", resumed.str("type"))
            assertEquals("2", resumed.str("number"))
            send(Frame.Text("""{"type":"finish"}"""))
            assertEquals("finished", event().str("type"))
        }
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            assertEquals("question", event().str("type"))
        }
    }

    @Test
    fun `hides other users sessions and limits concurrent interviews`() = testApplication {
        val h = setup(limiter = InterviewSessionLimiter(maxTotal = 1, maxPerUser = 1))
        val id = h.session()
        val other = h.session("bob")
        val client = ws()
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("bob")) }) {
            assertEquals("not_found", event().str("code"))
        }
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            assertEquals("question", event().str("type"))
            // 다른 사용자가 동시에 시작하면 서버 전체 한도 때문에 막힌다.
            client.webSocket("/ws/interviews/$other", request = { bearerAuth(token("bob")) }) {
                assertEquals("session_busy", event().str("code"))
            }
        }
        // 첫 면접 연결이 닫히면 자리가 풀린다. 서버가 정리하는 시간을 기다리며 다시 시도한다.
        var opened = false
        repeat(50) {
            if (!opened) {
                client.webSocket("/ws/interviews/$other", request = { bearerAuth(token("bob")) }) {
                    opened = event().str("type") == "question"
                }
                if (!opened) kotlinx.coroutines.delay(100)
            }
        }
        assertTrue(opened, "the slot must be released after the first interview disconnects")
    }

    @Test
    fun `a second connection to the same interview replaces the first instead of being refused`() = testApplication {
        val h = setup(limiter = InterviewSessionLimiter(maxTotal = 1, maxPerUser = 1))
        val id = h.session()
        val client = ws()
        client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
            assertEquals("question", event().str("type"))
            // 첫 연결이 아직 열려 있는 채로(서버는 끊긴 줄 모르는 상황) 같은 면접에 다시 붙는다.
            client.webSocket("/ws/interviews/$id", request = { bearerAuth(token("alice")) }) {
                val resumed = event()
                assertEquals("question", resumed.str("type"))
                assertEquals("1", resumed.str("number"))
            }
        }
    }

    @Test
    fun `limiter counts interviews not connections`() {
        val limiter = InterviewSessionLimiter(maxTotal = 2, maxPerUser = 1)
        assertTrue(limiter.tryAcquire("a", "s1"))
        assertTrue(limiter.tryAcquire("a", "s1"), "same interview again")
        assertEquals(false, limiter.tryAcquire("a", "s2"), "one interview per user")
        assertTrue(limiter.tryAcquire("b", "s3"))
        assertEquals(false, limiter.tryAcquire("c", "s4"), "server wide limit")
        limiter.release("a", "s1")
        assertEquals(false, limiter.tryAcquire("c", "s4"), "a connection is still attached to s1")
        limiter.release("a", "s1")
        assertTrue(limiter.tryAcquire("c", "s4"))
    }

    @Test
    fun `follow-up decisions are parsed leniently`() {
        val parse = moe.misakachan.chapssalddeok.domain.interview.InterviewFlow.Companion::parse
        assertEquals("왜 그랬나요?", parse("""설명: {"followUp": " 왜 그랬나요? "}"""))
        assertEquals(null, parse("""{"followUp": null}"""))
        assertEquals(null, parse("""{"followUp": "  "}"""))
        assertEquals(null, parse("형식 오류"))
    }

    @Test
    fun `sessions created without follow-ups never ask the model for one`() = testApplication {
        val h = setup()
        val userId = ExposedUserStore(h.db).upsertByFirebaseUid("alice", null, null).id
        val session = ExposedInterviewSessionStore(h.db).create(userId, followUp = false)
        ExposedInterviewQuestionStore(h.db).addBase(session.id, listOf("첫 질문입니다.", "둘째 질문입니다."))
        ws().webSocket("/ws/interviews/${session.id}", request = { bearerAuth(token("alice")) }) {
            val q1 = event()
            answer(q1.str("questionId"))
            assertEquals("transcript", event().str("type"))
            val q2 = event()
            assertEquals("2", q2.str("number"))
            assertEquals("0", q2.str("depth"))
            answer(q2.str("questionId"))
            assertEquals("transcript", event().str("type"))
            assertEquals("finished", event().str("type"))
        }
        assertTrue(h.llm.calls.isEmpty(), "no follow-up decisions are requested")
    }
}
