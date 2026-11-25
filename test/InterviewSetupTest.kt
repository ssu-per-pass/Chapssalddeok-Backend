package moe.misakachan.chapssalddeok

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedQuestionBankStore
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val FIVE = """["첫째 질문입니다.","둘째 질문입니다.","셋째 질문입니다.","넷째 질문입니다.","다섯째 질문입니다."]"""

class QuestionGeneratorTest {
    private fun generator(llm: FakeLlm, longContext: Set<String> = setOf("exaone")): Pair<QuestionGenerator, ExposedQuestionBankStore> {
        val db = Database.connect(migratedDataSource())
        val bank = ExposedQuestionBankStore(db)
        val router = AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(llm)), null, RecordingQuota())
        return QuestionGenerator(router, bank, longContextProviders = longContext) to bank
    }

    @Test
    fun `parses questions even when the model wraps the array in text`() {
        assertEquals(
            listOf("a", "b", "c"),
            QuestionGenerator.parseQuestions("물론이죠:\n```json\n[\"a\", \" b \", \"c\", \"c\", \"\"]\n```", 3),
        )
        assertNull(QuestionGenerator.parseQuestions("[\"only one\"]", 3))
        assertNull(QuestionGenerator.parseQuestions("no json here", 3))
        assertNull(QuestionGenerator.parseQuestions("[1, 2, 3]", 3))
    }

    @Test
    fun `second request for the same resume and role is served from the bank`() = runBlocking<Unit> {
        val llm = FakeLlm("exaone", reply = { FIVE })
        val (generator, bank) = generator(llm)
        val db = Database.connect(migratedDataSource())
        // 이력서가 있어야 외래 키가 맞으므로 같은 DB에 만든다.
        val resumeDb = Database.connect(migratedDataSource())
        val users = moe.misakachan.chapssalddeok.data.user.ExposedUserStore(resumeDb)
        val resumes = ExposedResumeStore(resumeDb)
        val resume = assertNotNull(resumes.create(users.upsertByFirebaseUid("u", null, null).id, "cv.pdf", "text", 5))
        val localBank = ExposedQuestionBankStore(resumeDb)
        val gen = QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(llm)), null, RecordingQuota()), localBank)
        val first = gen.baseQuestions(resume.id, "이력서 본문", "백엔드")
        val second = gen.baseQuestions(resume.id, "이력서 본문", "백엔드")
        assertEquals(5, first.size)
        assertEquals(first, second)
        assertEquals(1, llm.calls.size, "cached result must not call the model again")
        gen.baseQuestions(resume.id, "이력서 본문", "프론트엔드")
        assertEquals(2, llm.calls.size, "a different role is a different cache entry")
        assertNotNull(db)
        assertNotNull(generator)
        assertNotNull(bank)
    }

    @Test
    fun `retries once on malformed output then gives up`() = runBlocking<Unit> {
        val resumeDb = Database.connect(migratedDataSource())
        val users = moe.misakachan.chapssalddeok.data.user.ExposedUserStore(resumeDb)
        val resume = assertNotNull(ExposedResumeStore(resumeDb).create(users.upsertByFirebaseUid("u", null, null).id, "cv.pdf", "t", 5))
        var n = 0
        val flaky = FakeLlm("exaone", reply = { if (n++ == 0) "죄송합니다" else FIVE })
        val gen = QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(flaky)), null, RecordingQuota()), ExposedQuestionBankStore(resumeDb))
        assertEquals(5, gen.baseQuestions(resume.id, "x", null).size)
        assertEquals(2, flaky.calls.size)

        val broken = FakeLlm("exaone", reply = { "항상 형식 오류" })
        val gen2 = QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(broken)), null, RecordingQuota()), ExposedQuestionBankStore(resumeDb))
        assertFailsWith<AiUnavailableException> { gen2.baseQuestions(resume.id, "x", "다른 직무") }
        assertEquals(2, broken.calls.size)
    }

    @Test
    fun `short-context providers receive a truncated resume`() = runBlocking<Unit> {
        val resumeDb = Database.connect(migratedDataSource())
        val users = moe.misakachan.chapssalddeok.data.user.ExposedUserStore(resumeDb)
        val resume = assertNotNull(ExposedResumeStore(resumeDb).create(users.upsertByFirebaseUid("u", null, null).id, "cv.pdf", "t", 5))
        val text = "가".repeat(20_000)
        val groq = FakeLlm("groq", reply = { FIVE })
        QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(groq)), null, RecordingQuota()), ExposedQuestionBankStore(resumeDb))
            .baseQuestions(resume.id, text, "a")
        val exaone = FakeLlm("exaone", reply = { FIVE })
        QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(exaone)), null, RecordingQuota()), ExposedQuestionBankStore(resumeDb))
            .baseQuestions(resume.id, text, "b")
        assertTrue(groq.calls.single().last().content.length < 4_000)
        assertTrue(exaone.calls.single().last().content.length > 10_000)
    }
}

class InterviewCreationTest {
    private fun code(body: String) = Json.parseToJsonElement(body).jsonObject["code"]!!.jsonPrimitive.content

    private fun io.ktor.server.testing.ApplicationTestBuilder.setup(
        ds: javax.sql.DataSource,
        llm: FakeLlm?,
    ) {
        application {
            val db = Database.connect(ds)
            installErrorHandling()
            install(ContentNegotiation) { json() }
            install(WebSockets)
            install(Authentication) { firebase(PROJECT, testJwks) }
            val generator = llm?.let {
                QuestionGenerator(AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(it)), null, RecordingQuota()), ExposedQuestionBankStore(db))
            }
            configureRoutes(testServices(db, generator), FIREBASE_AUTH)
        }
    }

    private suspend fun io.ktor.client.HttpClient.userId(uid: String) =
        Json.parseToJsonElement(get("/api/v1/me") { bearerAuth(token(uid)) }.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

    private suspend fun io.ktor.client.HttpClient.create(uid: String, json: String) =
        post("/api/v1/interviews") {
            bearerAuth(token(uid))
            contentType(ContentType.Application.Json)
            setBody(json)
        }

    @Test
    fun `creates a session with ordered base questions from the resume`() = testApplication {
        val ds = migratedDataSource()
        val llm = FakeLlm("exaone", reply = { FIVE })
        setup(ds, llm)
        val db = Database.connect(ds)
        val resume = assertNotNull(ExposedResumeStore(db).create(client.userId("alice"), "cv.pdf", "Kotlin 프로젝트", 5))

        val response = client.create("alice", """{"resumeId":"${resume.id}","jobRole":" 백엔드 ","mode":"phone"}""")
        assertEquals(HttpStatusCode.Created, response.status)
        val session = Json.decodeFromString<InterviewSession>(response.bodyAsText())
        assertEquals(resume.id, session.resumeId)
        assertEquals("백엔드", session.jobRole)
        assertEquals("PHONE", session.mode)
        val questions = ExposedInterviewQuestionStore(db).list(session.id)
        assertEquals(listOf(10, 20, 30, 40, 50), questions.map { it.seq })
        assertEquals("첫째 질문입니다.", questions.first().text)
        assertTrue(questions.none { it.answered })
        assertTrue("Kotlin 프로젝트" in llm.calls.single().last().content)
        assertEquals(session, Json.decodeFromString<InterviewSession>(client.get("/api/v1/interviews/${session.id}") { bearerAuth(token("alice")) }.bodyAsText()))
    }

    @Test
    fun `rejects invalid requests`() = testApplication {
        val ds = migratedDataSource()
        setup(ds, FakeLlm("exaone", reply = { FIVE }))
        val db = Database.connect(ds)
        val resume = assertNotNull(ExposedResumeStore(db).create(client.userId("alice"), "cv.pdf", "text", 5))
        client.userId("bob")

        assertEquals(HttpStatusCode.NotFound, client.create("alice", """{"resumeId":"missing"}""").status)
        assertEquals(HttpStatusCode.NotFound, client.create("bob", """{"resumeId":"${resume.id}"}""").status)
        val badMode = client.create("alice", """{"resumeId":"${resume.id}","mode":"VIDEO"}""")
        assertEquals(HttpStatusCode.BadRequest, badMode.status)
        assertEquals("invalid_mode", code(badMode.bodyAsText()))
        val malformed = client.create("alice", """{"nope":""")
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertEquals("bad_request", code(malformed.bodyAsText()))
        assertEquals(HttpStatusCode.BadRequest, client.create("alice", """{"jobRole":"x"}""").status)
    }

    @Test
    fun `reports ai problems as 503 and keeps the bodyless form working`() = testApplication {
        val ds = migratedDataSource()
        setup(ds, null)
        val db = Database.connect(ds)
        val resume = assertNotNull(ExposedResumeStore(db).create(client.userId("alice"), "cv.pdf", "text", 5))
        val unconfigured = client.create("alice", """{"resumeId":"${resume.id}"}""")
        assertEquals(HttpStatusCode.ServiceUnavailable, unconfigured.status)
        assertEquals("ai_unconfigured", code(unconfigured.bodyAsText()))
        assertEquals(HttpStatusCode.Created, client.post("/api/v1/interviews") { bearerAuth(token("alice")) }.status)
    }

    @Test
    fun `provider outage returns ai_unavailable without leaving a session behind`() = testApplication {
        val ds = migratedDataSource()
        setup(ds, FakeLlm("exaone", fail = true))
        val db = Database.connect(ds)
        val resume = assertNotNull(ExposedResumeStore(db).create(client.userId("alice"), "cv.pdf", "text", 5))
        val response = client.create("alice", """{"resumeId":"${resume.id}"}""")
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("ai_unavailable", code(response.bodyAsText()))
    }

    @Test
    fun `question count and follow-up switch shape the session`() = testApplication {
        val ds = migratedDataSource()
        val seven = (1..7).joinToString(",", "[", "]") { "\"질문 $it 입니다.\"" }
        val llm = FakeLlm("exaone", reply = { seven })
        setup(ds, llm)
        val db = Database.connect(ds)
        val resume = assertNotNull(ExposedResumeStore(db).create(client.userId("alice"), "cv.pdf", "text", 5, jobRole = "안드로이드"))

        val short = client.create("alice", """{"resumeId":"${resume.id}","questionCount":3,"followUp":false}""")
        assertEquals(HttpStatusCode.Created, short.status)
        val session = Json.decodeFromString<InterviewSession>(short.bodyAsText())
        assertEquals(false, session.followUp)
        assertEquals("안드로이드", session.jobRole, "the resume's job role is the default")
        assertEquals(3, ExposedInterviewQuestionStore(db).list(session.id).size)

        val long = Json.decodeFromString<InterviewSession>(
            client.create("alice", """{"resumeId":"${resume.id}","questionCount":7}""").bodyAsText(),
        )
        assertEquals(true, long.followUp)
        assertEquals(7, ExposedInterviewQuestionStore(db).list(long.id).size)
        assertEquals(1, llm.calls.size, "all seven questions were generated once and cached")

        val bad = client.create("alice", """{"resumeId":"${resume.id}","questionCount":8}""")
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertEquals("invalid_question_count", code(bad.bodyAsText()))
    }

    @Test
    fun `given questions skip generation and need no resume`() = testApplication {
        val ds = migratedDataSource()
        val llm = FakeLlm("exaone", reply = { FIVE })
        setup(ds, llm)
        val db = Database.connect(ds)
        client.userId("alice")

        val retry = client.create("alice", """{"questions":["  갈등을 조율한 경험을 말해 주세요. "],"jobRole":"백엔드"}""")
        assertEquals(HttpStatusCode.Created, retry.status)
        val session = Json.decodeFromString<InterviewSession>(retry.bodyAsText())
        assertEquals(null, session.resumeId)
        assertEquals(listOf("갈등을 조율한 경험을 말해 주세요."), ExposedInterviewQuestionStore(db).list(session.id).map { it.text })
        assertTrue(llm.calls.isEmpty())

        assertEquals("invalid_questions", code(client.create("alice", """{"questions":[]}""").bodyAsText()))
        assertEquals("invalid_questions", code(client.create("alice", """{"questions":["${"가".repeat(301)}"]}""").bodyAsText()))
    }
}
