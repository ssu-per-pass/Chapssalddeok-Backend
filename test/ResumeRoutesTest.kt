package moe.misakachan.chapssalddeok

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.data.resume.PdfBoxTextExtractor
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import moe.misakachan.chapssalddeok.domain.resume.ResumeDetail
import moe.misakachan.chapssalddeok.domain.resume.ResumeSummary
import moe.misakachan.chapssalddeok.transport.ApiServices
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResumeRoutesTest {
    private fun ApplicationTestBuilder.configured(maxUploadBytes: Long = 5L * 1024 * 1024, maxResumes: Int = 5) {
        val ds = migratedDataSource()
        application { resumeModule(ds, maxUploadBytes, maxResumes) }
    }

    private fun Application.resumeModule(ds: javax.sql.DataSource, maxUploadBytes: Long, maxResumes: Int) {
        val db = Database.connect(ds)
        install(ContentNegotiation) { json() }
        install(io.ktor.server.websocket.WebSockets)
        install(Authentication) { firebase(PROJECT, testJwks) }
        configureRoutes(testServices(db, null, maxUploadBytes, maxResumes), FIREBASE_AUTH)
    }

    private suspend fun HttpClient.upload(
        uid: String?,
        bytes: ByteArray,
        field: String = "file",
        name: String = "cv.pdf",
        jobRole: String? = null,
    ): HttpResponse =
        submitFormWithBinaryData(
            url = "/api/v1/resumes",
            formData = formData {
                if (jobRole != null) append("jobRole", jobRole)
                append(field, bytes, Headers.build {
                    append(HttpHeaders.ContentType, "application/pdf")
                    append(HttpHeaders.ContentDisposition, "filename=\"$name\"")
                })
            },
        ) { if (uid != null) bearerAuth(token(uid)) }

    private fun code(r: String) = Json.parseToJsonElement(r).jsonObject["code"]!!.jsonPrimitive.content

    @Test
    fun `upload extracts text and the resume can be listed read and deleted`() = testApplication {
        configured()
        val pdf = samplePdf(listOf("Kotlin Android developer"))
        val created = client.upload("alice", pdf, name = "C:\\\\fakepath\\\\내 이력서.pdf")
        assertEquals(HttpStatusCode.Created, created.status)
        val summary = Json.decodeFromString<ResumeSummary>(created.bodyAsText())
        assertEquals("내 이력서.pdf", summary.fileName)

        val list = Json.decodeFromString<List<ResumeSummary>>(client.get("/api/v1/resumes") { bearerAuth(token("alice")) }.bodyAsText())
        assertEquals(listOf(summary), list)
        val detail = Json.decodeFromString<ResumeDetail>(client.get("/api/v1/resumes/${summary.id}") { bearerAuth(token("alice")) }.bodyAsText())
        assertTrue("Kotlin Android developer" in detail.text)

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/resumes/${summary.id}") { bearerAuth(token("alice")) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/resumes/${summary.id}") { bearerAuth(token("alice")) }.status)
    }

    @Test
    fun `resumes are private to their owner and require auth`() = testApplication {
        configured()
        val id = Json.decodeFromString<ResumeSummary>(client.upload("alice", samplePdf(listOf("secret"))).bodyAsText()).id
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/resumes/$id") { bearerAuth(token("bob")) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/resumes/$id") { bearerAuth(token("bob")) }.status)
        assertEquals("[]", client.get("/api/v1/resumes") { bearerAuth(token("bob")) }.bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, client.upload(null, samplePdf(listOf("x"))).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/resumes").status)
    }

    @Test
    fun `rejects bad uploads with specific codes`() = testApplication {
        configured(maxUploadBytes = 20_000)
        val notPdf = client.upload("alice", "plain text".toByteArray())
        assertEquals(HttpStatusCode.BadRequest, notPdf.status)
        assertEquals("invalid_pdf", code(notPdf.bodyAsText()))

        val noText = client.upload("alice", samplePdf(listOf(null)))
        assertEquals(HttpStatusCode.UnprocessableEntity, noText.status)
        assertEquals("no_text", code(noText.bodyAsText()))

        val wrongField = client.upload("alice", samplePdf(listOf("x")), field = "document")
        assertEquals(HttpStatusCode.BadRequest, wrongField.status)
        assertEquals("missing_file", code(wrongField.bodyAsText()))

        val huge = client.upload("alice", ByteArray(200_000) { 1 })
        assertEquals(HttpStatusCode.PayloadTooLarge, huge.status)
        assertEquals("payload_too_large", code(huge.bodyAsText()))
        assertEquals("[]", client.get("/api/v1/resumes") { bearerAuth(token("alice")) }.bodyAsText())
    }

    @Test
    fun `stops accepting resumes at the per-user limit`() = testApplication {
        configured(maxResumes = 2)
        repeat(2) { assertEquals(HttpStatusCode.Created, client.upload("alice", samplePdf(listOf("cv $it"))).status) }
        val third = client.upload("alice", samplePdf(listOf("cv 3")))
        assertEquals(HttpStatusCode.Conflict, third.status)
        assertEquals("resume_limit_reached", code(third.bodyAsText()))
        assertEquals(HttpStatusCode.Created, client.upload("bob", samplePdf(listOf("bob cv"))).status)
    }

    @Test
    fun `a resume carries the job role it is used for`() = testApplication {
        configured()
        val created = Json.decodeFromString<ResumeSummary>(
            client.upload("alice", samplePdf(listOf("Kotlin")), jobRole = "  안드로이드 개발 ").bodyAsText(),
        )
        assertEquals("안드로이드 개발", created.jobRole)

        suspend fun patchRole(uid: String, body: String) = client.patch("/api/v1/resumes/${created.id}") {
            bearerAuth(token(uid))
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        val changed = patchRole("alice", """{"jobRole":"백엔드"}""")
        assertEquals(HttpStatusCode.OK, changed.status)
        assertEquals("백엔드", Json.decodeFromString<ResumeSummary>(changed.bodyAsText()).jobRole)
        val detail = Json.decodeFromString<ResumeDetail>(client.get("/api/v1/resumes/${created.id}") { bearerAuth(token("alice")) }.bodyAsText())
        assertEquals("백엔드", detail.jobRole)

        assertEquals(null, Json.decodeFromString<ResumeSummary>(patchRole("alice", """{"jobRole":" "}""").bodyAsText()).jobRole)
        assertEquals(HttpStatusCode.NotFound, patchRole("bob", """{"jobRole":"x"}""").status)
        val tooLong = patchRole("alice", """{"jobRole":"${"a".repeat(101)}"}""")
        assertEquals(HttpStatusCode.BadRequest, tooLong.status)
        assertEquals("invalid_job_role", code(tooLong.bodyAsText()))
        val badUpload = client.upload("alice", samplePdf(listOf("Kotlin")), jobRole = "a".repeat(101))
        assertEquals("invalid_job_role", code(badUpload.bodyAsText()))
    }

    @Test
    fun `the profile can be read and partly updated`() = testApplication {
        configured()
        suspend fun patchMe(body: String) = client.patch("/api/v1/me") {
            bearerAuth(token("alice"))
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        val before = Json.parseToJsonElement(client.get("/api/v1/me") { bearerAuth(token("alice")) }.bodyAsText()).jsonObject
        assertEquals("alice@example.com", before["email"]!!.jsonPrimitive.content)

        val updated = patchMe("""{"displayName":" 앨리스 ","jobRole":"백엔드","careerLevel":"신입","jobStatus":"구직 중"}""")
        assertEquals(HttpStatusCode.OK, updated.status)
        val body = Json.parseToJsonElement(updated.bodyAsText()).jsonObject
        assertEquals("앨리스", body["displayName"]!!.jsonPrimitive.content)
        assertEquals("백엔드", body["jobRole"]!!.jsonPrimitive.content)
        assertEquals("alice@example.com", body["email"]!!.jsonPrimitive.content, "fields not sent are kept")

        val cleared = Json.parseToJsonElement(patchMe("""{"jobRole":""}""").bodyAsText()).jsonObject
        assertEquals(JsonNull, cleared["jobRole"])
        assertEquals("신입", cleared["careerLevel"]!!.jsonPrimitive.content)
        val again = Json.parseToJsonElement(client.get("/api/v1/me") { bearerAuth(token("alice")) }.bodyAsText()).jsonObject
        assertEquals("앨리스", again["displayName"]!!.jsonPrimitive.content, "signing in again keeps the edited name")

        val bad = patchMe("""{"email":"not-an-email"}""")
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertEquals("invalid_profile", code(bad.bodyAsText()))
        assertEquals(HttpStatusCode.BadRequest, patchMe("""{"careerLevel":"${"a".repeat(51)}"}""").status)
    }
}
