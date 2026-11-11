package moe.misakachan.chapssalddeok

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.data.interview.ExposedQuestionBankStore
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.jetbrains.exposed.v1.jdbc.Database
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val FIVE_QUESTIONS = """["첫째 질문입니다.","둘째 질문입니다.","셋째 질문입니다.","넷째 질문입니다.","다섯째 질문입니다."]"""

class PhoneScheduleTest {
    private val now = Instant.parse("2026-12-01T00:00:00Z")

    private fun at(minutes: Long) = now.plusSeconds(minutes * 60).toString()

    private fun ApplicationTestBuilder.setup(ds: DataSource) {
        application {
            val db = Database.connect(ds)
            installErrorHandling()
            install(ContentNegotiation) { json() }
            install(WebSockets)
            install(Authentication) { firebase(PROJECT, testJwks) }
            val generator = QuestionGenerator(
                AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(FakeLlm("exaone", reply = { FIVE_QUESTIONS }))), null, RecordingQuota()),
                ExposedQuestionBankStore(db),
            )
            configureRoutes(testServices(db, generator, clock = Clock.fixed(now, ZoneOffset.UTC)), FIREBASE_AUTH)
        }
    }

    private suspend fun HttpClient.userId(uid: String) =
        Json.parseToJsonElement(get("/api/v1/me") { bearerAuth(token(uid)) }.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

    private suspend fun HttpClient.json(uid: String, path: String, body: String) = post(path) {
        bearerAuth(token(uid))
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun HttpClient.schedule(uid: String, resumeId: String, time: String, extra: String = "") =
        json(uid, "/api/v1/phone-schedules", """{"resumeId":"$resumeId","scheduledAt":"$time"$extra}""")

    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    private suspend fun ApplicationTestBuilder.resume(ds: DataSource, uid: String): String {
        val id = client.userId(uid)
        return assertNotNull(ExposedResumeStore(Database.connect(ds)).create(id, "cv.pdf", "이력서 본문", 5)).id
    }

    @Test
    fun `creates lists and deletes schedules in time order`() = testApplication {
        val ds = migratedDataSource()
        setup(ds)
        val resume = resume(ds, "alice")

        val later = client.schedule("alice", resume, at(120), ",\"jobRole\":\" 백엔드 \"")
        assertEquals(HttpStatusCode.Created, later.status)
        val laterBody = later.obj()
        assertEquals("scheduled", laterBody.str("status"))
        assertEquals("백엔드", laterBody.str("jobRole"))
        assertEquals(at(120), laterBody.str("scheduledAt"))
        val sooner = client.schedule("alice", resume, at(10)).obj()

        val listed = Json.parseToJsonElement(client.get("/api/v1/phone-schedules") { bearerAuth(token("alice")) }.bodyAsText()).jsonArray
        assertEquals(listOf(sooner.str("id"), laterBody.str("id")), listed.map { it.jsonObject.str("id") })

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/phone-schedules/${sooner.str("id")}") { bearerAuth(token("alice")) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/phone-schedules/${sooner.str("id")}") { bearerAuth(token("alice")) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/phone-schedules/${laterBody.str("id")}") { bearerAuth(token("bob")) }.status)
    }

    @Test
    fun `accepts offsets and rejects bad times, resumes and too many schedules`() = testApplication {
        val ds = migratedDataSource()
        setup(ds)
        val resume = resume(ds, "alice")
        client.userId("bob")

        assertEquals(HttpStatusCode.Created, client.schedule("alice", resume, "2026-12-01T09:30:00+09:00").status, "09:30 KST is 00:30 UTC")
        for (bad in listOf("tomorrow", "2026-12-01T00:00:30Z", "2026-11-30T23:00:00Z", at(31L * 24 * 60))) {
            val response = client.schedule("alice", resume, bad)
            assertEquals(HttpStatusCode.BadRequest, response.status, bad)
            assertEquals("invalid_schedule_time", response.obj().str("code"))
        }
        assertEquals("invalid_job_role", client.schedule("alice", resume, at(30), ",\"jobRole\":\"${"x".repeat(101)}\"").obj().str("code"))
        assertEquals(HttpStatusCode.NotFound, client.schedule("alice", "missing", at(30)).status)
        assertEquals(HttpStatusCode.NotFound, client.schedule("bob", resume, at(30)).status, "someone else's resume")

        repeat(9) { assertEquals(HttpStatusCode.Created, client.schedule("alice", resume, at(60L + it)).status) }
        val over = client.schedule("alice", resume, at(200))
        assertEquals(HttpStatusCode.Conflict, over.status)
        assertEquals("schedule_limit_reached", over.obj().str("code"))
    }

    @Test
    fun `starting an interview from a schedule uses it up exactly once`() = testApplication {
        val ds = migratedDataSource()
        setup(ds)
        val resume = resume(ds, "alice")
        val scheduleId = client.schedule("alice", resume, at(5)).obj().str("id")

        val wrongMode = client.json("alice", "/api/v1/interviews", """{"resumeId":"$resume","mode":"MOCK","scheduleId":"$scheduleId"}""")
        assertEquals("invalid_mode", wrongMode.obj().str("code"))
        assertEquals(HttpStatusCode.NotFound, client.json("bob", "/api/v1/interviews", """{"resumeId":"$resume","mode":"PHONE","scheduleId":"$scheduleId"}""").status)
        assertEquals(HttpStatusCode.NotFound, client.json("alice", "/api/v1/interviews", """{"resumeId":"$resume","mode":"PHONE","scheduleId":"nope"}""").status)

        val started = client.json("alice", "/api/v1/interviews", """{"resumeId":"$resume","mode":"PHONE","scheduleId":"$scheduleId"}""")
        assertEquals(HttpStatusCode.Created, started.status)
        val sessionId = started.obj().str("id")

        val stored = Json.parseToJsonElement(client.get("/api/v1/phone-schedules?status=started") { bearerAuth(token("alice")) }.bodyAsText()).jsonArray.single().jsonObject
        assertEquals(sessionId, stored.str("sessionId"))
        assertEquals(0, Json.parseToJsonElement(client.get("/api/v1/phone-schedules?status=scheduled") { bearerAuth(token("alice")) }.bodyAsText()).jsonArray.size)

        val again = client.json("alice", "/api/v1/interviews", """{"resumeId":"$resume","mode":"PHONE","scheduleId":"$scheduleId"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals("schedule_not_available", again.obj().str("code"))
        val sessions = Json.parseToJsonElement(client.get("/api/v1/interviews") { bearerAuth(token("alice")) }.bodyAsText()).jsonArray
        assertEquals(listOf(sessionId), sessions.map { it.jsonObject.str("sessionId") }, "the refused attempt leaves no session behind")
    }
}
