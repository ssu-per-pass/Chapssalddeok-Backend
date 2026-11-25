package moe.misakachan.chapssalddeok

import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionLimiter
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator
import moe.misakachan.chapssalddeok.transport.InterviewSocketConfig
import moe.misakachan.chapssalddeok.data.migration.Migrator
import moe.misakachan.chapssalddeok.data.phone.ExposedPhoneScheduleStore
import moe.misakachan.chapssalddeok.data.report.ExposedClientMetricsStore
import moe.misakachan.chapssalddeok.data.report.ExposedReportStore
import moe.misakachan.chapssalddeok.domain.report.AnswerEvaluator
import moe.misakachan.chapssalddeok.domain.report.ReportService
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.data.resume.PdfBoxTextExtractor
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession
import moe.misakachan.chapssalddeok.domain.user.User
import moe.misakachan.chapssalddeok.transport.ApiServices
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.h2.jdbcx.JdbcDataSource
import org.jetbrains.exposed.v1.jdbc.Database
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

internal const val PROJECT = "chapssalddeok-test"

private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

internal val testJwks = JwkProvider {
    val b64 = Base64.getUrlEncoder().withoutPadding()
    val pub = keyPair.public as RSAPublicKey
    Jwk.fromValues(
        mapOf(
            "kid" to "k1", "kty" to "RSA", "alg" to "RS256", "use" to "sig",
            "n" to b64.encodeToString(pub.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()),
            "e" to b64.encodeToString(pub.publicExponent.toByteArray()),
        ),
    )
}

internal fun token(uid: String, project: String = PROJECT, email: String? = "$uid@example.com"): String =
    JWT.create().withKeyId("k1")
        .withIssuer("https://securetoken.google.com/$project")
        .withAudience(project)
        .withSubject(uid)
        .also { if (email != null) it.withClaim("email", email) }
        .withExpiresAt(java.util.Date(System.currentTimeMillis() + 60_000))
        .sign(Algorithm.RSA256(keyPair.public as RSAPublicKey, keyPair.private as RSAPrivateKey))

private var dbCounter = 0

internal fun migratedDataSource(): DataSource {
    val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:cs-${dbCounter++};MODE=PostgreSQL;DB_CLOSE_DELAY=-1") }
    Migrator(ds).migrate()
    return ds
}

internal fun testServices(
    database: Database,
    generator: QuestionGenerator? = null,
    maxUploadBytes: Long = 5L * 1024 * 1024,
    maxResumes: Int = 5,
    router: AiRouter? = null,
    socketConfig: InterviewSocketConfig = InterviewSocketConfig(),
    sessionLimiter: InterviewSessionLimiter = InterviewSessionLimiter(),
    clock: java.time.Clock = java.time.Clock.systemUTC(),
): ApiServices {
    val questions = ExposedInterviewQuestionStore(database)
    val clientMetrics = ExposedClientMetricsStore(database)
    return ApiServices(
        ExposedUserStore(database), ExposedInterviewSessionStore(database), ExposedResumeStore(database), PdfBoxTextExtractor(),
        questions, clientMetrics, ReportService(questions, clientMetrics, ExposedReportStore(database), router?.let { AnswerEvaluator(it) }),
        ExposedPhoneScheduleStore(database),
        generator, router,
        maxUploadBytes = maxUploadBytes, maxResumesPerUser = maxResumes, clock = clock,
        sessionLimiter = sessionLimiter, socketConfig = socketConfig,
    )
}

private fun Application.testModule(ds: DataSource) {
    val database = Database.connect(ds)
    install(ContentNegotiation) { json() }
    install(WebSockets)
    install(Authentication) { firebase(PROJECT, testJwks) }
    configureRoutes(testServices(database), FIREBASE_AUTH)
}

private fun ApplicationTestBuilder.configured(ds: DataSource = migratedDataSource()) {
    application { testModule(ds) }
}

class ServerTest {
    @Test
    fun `application starts and exposes health`() = testApplication {
        // 로컬 .env(원격 DB 터널 등)에 따라 결과가 바뀌지 않도록 빈 설정으로 띄운다.
        application { configure(emptyMap()) }
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
    }

    @Test
    fun `api is closed when database or auth is not configured`() = testApplication {
        application {
            install(ContentNegotiation) { json() }
            configureRoutes(null, null)
        }
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.post("/api/v1/interviews").status)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/v1/me").status)
    }

    @Test
    fun `protected routes reject missing wrong-audience and forged tokens`() = testApplication {
        configured()
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me") { bearerAuth(token("u1", project = "other")) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me") { bearerAuth("not.a.jwt") }.status)
        val body = client.get("/api/v1/me").bodyAsText()
        assertEquals("unauthorized", Json.parseToJsonElement(body).let { (it as kotlinx.serialization.json.JsonObject)["code"].toString().trim('"') })
    }

    @Test
    fun `me creates the user once per firebase uid`() = testApplication {
        configured()
        val first = Json.decodeFromString<User>(client.get("/api/v1/me") { bearerAuth(token("alice")) }.bodyAsText())
        val again = Json.decodeFromString<User>(client.get("/api/v1/me") { bearerAuth(token("alice")) }.bodyAsText())
        val other = Json.decodeFromString<User>(client.get("/api/v1/me") { bearerAuth(token("bob")) }.bodyAsText())
        assertEquals(first, again)
        assertEquals("alice@example.com", first.email)
        assertNotEquals(first.id, other.id)
    }

    @Test
    fun `sessions are scoped to their owner and websocket requires auth`() = testApplication {
        configured()
        val created = client.post("/api/v1/interviews") { bearerAuth(token("alice")) }
        assertEquals(HttpStatusCode.Created, created.status)
        val session = Json.decodeFromString<InterviewSession>(created.bodyAsText())
        val own = client.get("/api/v1/interviews/${session.id}") { bearerAuth(token("alice")) }
        assertEquals(session, Json.decodeFromString<InterviewSession>(own.bodyAsText()))
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/interviews/${session.id}") { bearerAuth(token("bob")) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/interviews/missing") { bearerAuth(token("alice")) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/interviews").status)

        // 소켓은 인증 없이는 업그레이드가 거절된다. 면접 이벤트 흐름은 InterviewSocketTest에서 검증한다.
        val wsClient = createClient { install(ClientWebSockets) }
        kotlin.test.assertFailsWith<Exception> { wsClient.webSocket("/ws/interviews/${session.id}") { } }
        wsClient.close()
    }

    @Test
    fun `user store survives concurrent first requests`() = runBlocking {
        val store = ExposedUserStore(Database.connect(migratedDataSource()))
        val users = kotlinx.coroutines.coroutineScope {
            (1..8).map { async(kotlinx.coroutines.Dispatchers.IO) { store.upsertByFirebaseUid("same", null, null) } }.awaitAll()
        }
        assertEquals(1, users.map { it.id }.toSet().size)
    }
}
