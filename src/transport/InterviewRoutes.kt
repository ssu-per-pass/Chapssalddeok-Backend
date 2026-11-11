package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import kotlinx.serialization.Serializable
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.interview.InterviewMode
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator

@Serializable
data class CreateInterviewRequest(val resumeId: String, val jobRole: String? = null, val mode: String = InterviewMode.MOCK)

private fun ApplicationCall.hasBody() = request.header(HttpHeaders.ContentType) != null

/**
 * 본문이 없으면 빈 세션만 만든다(연결 확인용). 본문이 있으면 이력서로 기본 질문을 확보해 질문까지 저장한다.
 */
internal suspend fun RoutingContext.createInterview(services: ApiServices) {
    val user = call.currentUser(services.users)
    if (!call.hasBody()) return call.respond(HttpStatusCode.Created, services.sessions.create(user.id))

    val request = call.receive<CreateInterviewRequest>()
    val mode = request.mode.uppercase()
    if (mode !in InterviewMode.all) {
        return call.respond(HttpStatusCode.BadRequest, ApiError("invalid_mode", "mode must be one of ${InterviewMode.all}"))
    }
    if ((request.jobRole?.length ?: 0) > 100) {
        return call.respond(HttpStatusCode.BadRequest, ApiError("invalid_job_role", "jobRole must be at most 100 characters"))
    }
    val resume = services.resumes.find(user.id, request.resumeId)
        ?: return call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
    val generator = services.generator
        ?: return call.respond(HttpStatusCode.ServiceUnavailable, ApiError("ai_unconfigured", "AI provider is not configured"))

    val role = QuestionGenerator.normalizeRole(request.jobRole)
    val questions = try {
        generator.baseQuestions(resume.id, resume.text, role)
    } catch (e: AiUnavailableException) {
        return call.respond(HttpStatusCode.ServiceUnavailable, ApiError("ai_unavailable", "AI providers are unavailable right now"))
    }
    val session = services.sessions.create(user.id, resume.id, role, mode)
    services.questions.addBase(session.id, questions)
    call.respond(HttpStatusCode.Created, session)
}
