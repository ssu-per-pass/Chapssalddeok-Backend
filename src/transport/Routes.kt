package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import moe.misakachan.chapssalddeok.auth.FirebaseIdentity
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.integration.PdfTextExtractor
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionLimiter
import moe.misakachan.chapssalddeok.domain.interview.InterviewQuestionStore
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionStore
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator
import moe.misakachan.chapssalddeok.domain.phone.PhoneScheduleStore
import moe.misakachan.chapssalddeok.domain.report.ClientMetricsStore
import moe.misakachan.chapssalddeok.domain.report.ReportService
import moe.misakachan.chapssalddeok.domain.resume.ResumeStore
import moe.misakachan.chapssalddeok.domain.user.User
import moe.misakachan.chapssalddeok.domain.user.UserStore

@Serializable
data class ApiStatus(val status: String)

/** 모든 오류 응답의 공통 형식. */
@Serializable
data class ApiError(val code: String, val message: String)

class ApiServices(
    val users: UserStore,
    val sessions: InterviewSessionStore,
    val resumes: ResumeStore,
    val pdf: PdfTextExtractor,
    val questions: InterviewQuestionStore,
    val clientMetrics: ClientMetricsStore,
    val reports: ReportService,
    val phoneSchedules: PhoneScheduleStore,
    /** AI 키가 없으면 null. 이 경우 이력서 기반 면접 생성은 503으로 닫힌다. */
    val generator: QuestionGenerator?,
    /** STT·꼬리질문용. AI 키가 없으면 null이고 면접 소켓은 열리지 않는다. */
    val router: AiRouter? = null,
    val maxUploadBytes: Long = 5L * 1024 * 1024,
    val maxResumesPerUser: Int = 5,
    val clock: java.time.Clock = java.time.Clock.systemUTC(),
    val sessionLimiter: InterviewSessionLimiter = InterviewSessionLimiter(),
    /** 면접 id → 지금 붙어 있는 소켓. 재접속 시 이전 연결을 닫는 데 쓴다. */
    val activeSockets: java.util.concurrent.ConcurrentHashMap<String, io.ktor.server.websocket.DefaultWebSocketServerSession> =
        java.util.concurrent.ConcurrentHashMap(),
    val socketConfig: InterviewSocketConfig = InterviewSocketConfig(),
)

/**
 * `/health`만 인증 없이 열린다. 데이터베이스나 인증이 구성되지 않으면 `/api/v1` 하위 전체가 503으로 닫힌다(fail closed).
 */
fun Application.configureRoutes(services: ApiServices?, authName: String?) {
    routing {
        get("/health") { call.respond(ApiStatus("ok")) }
        if (services == null || authName == null) {
            val code = if (services == null) "database_unconfigured" else "auth_unconfigured"
            route("/api/v1/{path...}") {
                handle { call.respond(HttpStatusCode.ServiceUnavailable, ApiError(code, "Service is not configured")) }
            }
        } else {
            authenticate(authName) {
                apiRoutes(services)
                interviewSocket(services)
            }
        }
    }
}

internal suspend fun ApplicationCall.currentUser(users: UserStore): User {
    val identity = checkNotNull(principal<FirebaseIdentity>()) { "authenticated route without principal" }
    return users.upsertByFirebaseUid(identity.uid, identity.email, identity.name)
}

private fun Route.apiRoutes(services: ApiServices) {
    route("/api/v1") {
        get("/me") { call.respond(call.currentUser(services.users)) }
        resumeRoutes(services)
        route("/phone-schedules") { phoneScheduleRoutes(services) }
        route("/interviews") {
            post { createInterview(services) }
            reportRoutes(services)
            get("/{id}") {
                val user = call.currentUser(services.users)
                val session = services.sessions.find(user.id, call.parameters["id"].orEmpty())
                if (session == null) call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Interview session not found"))
                else call.respond(session)
            }
        }
    }
}
