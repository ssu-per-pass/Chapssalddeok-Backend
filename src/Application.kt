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
import moe.misakachan.chapssalddeok.config.AiConfig
import moe.misakachan.chapssalddeok.config.AppEnv
import moe.misakachan.chapssalddeok.data.DatabaseConfig
import moe.misakachan.chapssalddeok.data.DatabaseResources
import moe.misakachan.chapssalddeok.data.ai.ExposedUsageLedger
import moe.misakachan.chapssalddeok.data.ai.aiHttpClient
import moe.misakachan.chapssalddeok.data.ai.buildAi
import moe.misakachan.chapssalddeok.data.interview.ExposedInterviewQuestionStore
import moe.misakachan.chapssalddeok.data.phone.ExposedPhoneScheduleStore
import moe.misakachan.chapssalddeok.data.report.ExposedClientMetricsStore
import moe.misakachan.chapssalddeok.data.report.ExposedReportStore
import moe.misakachan.chapssalddeok.domain.report.AnswerEvaluator
import moe.misakachan.chapssalddeok.domain.report.ReportService
import moe.misakachan.chapssalddeok.data.interview.ExposedQuestionBankStore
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

/**
 * `application.yaml`이 부르는 진입점. 매개변수를 두면 Ktor DI가 그 값을 주입하려다 실패하므로
 * 매개변수 없이 두고, 환경을 받는 [configure]로 넘긴다.
 */
fun Application.module() = configure(AppEnv.load())

/** [env]는 운영에서는 환경 변수와 `.env`. 테스트는 빈 맵을 넘겨 로컬 설정과 무관하게 띄운다. */
fun Application.configure(env: Map<String, String>) {
    val databaseConfig = DatabaseConfig.fromEnvironment(env)
    val database = databaseConfig?.let(::DatabaseResources)
    if (database != null) {
        monitor.subscribe(ApplicationStopped) { database.close() }
        val applied = database.migrateIfEnabled()
        if (applied.isNotEmpty()) log.info("Applied migrations: {}", applied)
    }
    val pdfExtractor = PdfBoxTextExtractor()
    val firebaseProjectId = env["FIREBASE_PROJECT_ID"]?.takeIf { it.isNotBlank() }
    val aiConfig = AiConfig.fromEnv(env)
    val ai = if (database != null) {
        val http = aiHttpClient()
        monitor.subscribe(ApplicationStopped) { http.close() }
        buildAi(aiConfig, http, ExposedUsageLedger(database.database), ExposedQuestionBankStore(database.database))
    } else null
    // 어떤 공급자가 켜졌는지만 남긴다(키 값은 기록하지 않는다).
    log.info(
        "AI providers: {} / stt: {}",
        ai?.llmRoutes?.values?.flatten()?.map { it.name }?.distinct() ?: "none",
        ai?.stt?.name ?: "none",
    )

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
        services = if (database != null) {
            val questions = get<ExposedInterviewQuestionStore>()
            val clientMetrics = ExposedClientMetricsStore(database.database)
            ApiServices(
                get<ExposedUserStore>(), get<ExposedInterviewSessionStore>(), get<ExposedResumeStore>(), pdfExtractor,
                questions, clientMetrics,
                ReportService(questions, clientMetrics, ExposedReportStore(database.database), ai?.router?.let { AnswerEvaluator(it) }),
                ExposedPhoneScheduleStore(database.database),
                generator = ai?.generator, router = ai?.router,
            )
        } else null,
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
