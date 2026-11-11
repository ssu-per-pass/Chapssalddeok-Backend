package moe.misakachan.chapssalddeok

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.websocket.WebSockets
import moe.misakachan.chapssalddeok.auth.FIREBASE_AUTH
import moe.misakachan.chapssalddeok.auth.firebase
import moe.misakachan.chapssalddeok.auth.googleJwkProvider
import moe.misakachan.chapssalddeok.data.DatabaseConfig
import moe.misakachan.chapssalddeok.data.DatabaseResources
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewSessionStore
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.data.resume.PdfBoxTextExtractor
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import moe.misakachan.chapssalddeok.transport.ApiError
import moe.misakachan.chapssalddeok.transport.ApiServices
import moe.misakachan.chapssalddeok.transport.configureRoutes
import org.koin.dsl.module
import org.koin.ktor.ext.get
import org.koin.ktor.plugin.Koin
import org.koin.logger.slf4jLogger

fun Application.module() {
    val databaseConfig = DatabaseConfig.fromEnvironment()
    val database = databaseConfig?.let(::DatabaseResources)
    if (database != null) {
        monitor.subscribe(ApplicationStopped) { database.close() }
        val applied = database.migrateIfEnabled()
        if (applied.isNotEmpty()) log.info("Applied migrations: {}", applied)
    }
    val pdfExtractor = PdfBoxTextExtractor()
    val firebaseProjectId = System.getenv("FIREBASE_PROJECT_ID")?.takeIf { it.isNotBlank() }

    install(ContentNegotiation) { json() }
    install(WebSockets) { maxFrameSize = 64 * 1024 }
    installErrorHandling()
    install(Koin) {
        slf4jLogger()
        modules(module {
            if (database != null) {
                single { ExposedUserStore(database.database) }
                single { ExposedInterviewSessionStore(database.database) }
                single { ExposedResumeStore(database.database) }
                single { ExposedInterviewQuestionStore(database.database) }
            }
        })
    }
    if (firebaseProjectId != null) {
        install(Authentication) { firebase(firebaseProjectId, googleJwkProvider()) }
    }
    configureRoutes(
        services = if (database != null) ApiServices(
            get<ExposedUserStore>(), get<ExposedInterviewSessionStore>(), get<ExposedResumeStore>(), pdfExtractor,
            get<ExposedInterviewQuestionStore>(), generator = null,
        ) else null,
        authName = if (firebaseProjectId != null) FIREBASE_AUTH else null,
    )
}

/** 모든 오류를 `{ code, message }` 형식으로 바꾼다. */
fun Application.installErrorHandling() {
    install(StatusPages) {
        exception<io.ktor.server.plugins.BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "Malformed request"))
        }
        exception<io.ktor.serialization.ContentConvertException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "Malformed request body"))
        }
        exception<Throwable> { call, cause ->
            call.application.log.error("Unhandled error", cause)
            call.respond(HttpStatusCode.InternalServerError, ApiError("internal_error", "Unexpected server error"))
        }
    }
}
