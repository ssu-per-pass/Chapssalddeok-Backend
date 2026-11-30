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
import moe.misakachan.chapssalddeok.domain.phone.PhoneScheduleStatus

@Serializable
data class CreateInterviewRequest(
    /** [questions]가 없으면 필수. 이력서로 기본 질문을 만든다. */
    val resumeId: String? = null,
    val jobRole: String? = null,
    val mode: String = InterviewMode.MOCK,
    /** 전화 면접 예약에서 시작할 때의 예약 id. `mode`는 PHONE이어야 한다. */
    val scheduleId: String? = null,
    /** 기본 질문 수(면접 길이). */
    val questionCount: Int = QuestionGenerator.DEFAULT_COUNT,
    /** false면 꼬리질문 없이 기본 질문만 묻는다. */
    val followUp: Boolean = true,
    /** 질문을 직접 정한다(리포트에서 한 문항 다시 연습하기 등). 있으면 AI로 질문을 만들지 않고 [questionCount]는 무시한다. */
    val questions: List<String>? = null,
)

private const val MAX_QUESTION_CHARS = 300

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
    val customQuestions = request.questions?.map { it.trim() }?.filter { it.isNotEmpty() }
    if (customQuestions != null &&
        (customQuestions.size !in QuestionGenerator.MIN_COUNT..QuestionGenerator.MAX_COUNT || customQuestions.any { it.length > MAX_QUESTION_CHARS })
    ) {
        return call.respond(
            HttpStatusCode.BadRequest,
            ApiError("invalid_questions", "questions must have ${QuestionGenerator.MIN_COUNT}..${QuestionGenerator.MAX_COUNT} items of at most $MAX_QUESTION_CHARS characters"),
        )
    }
    if (customQuestions == null && request.questionCount !in QuestionGenerator.MIN_COUNT..QuestionGenerator.MAX_COUNT) {
        return call.respond(
            HttpStatusCode.BadRequest,
            ApiError("invalid_question_count", "questionCount must be in ${QuestionGenerator.MIN_COUNT}..${QuestionGenerator.MAX_COUNT}"),
        )
    }
    if (customQuestions == null && request.resumeId == null) {
        return call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "resumeId is required unless questions are given"))
    }
    val schedule = request.scheduleId?.let { scheduleId ->
        if (mode != InterviewMode.PHONE) {
            return call.respond(HttpStatusCode.BadRequest, ApiError("invalid_mode", "scheduleId requires mode PHONE"))
        }
        val found = services.phoneSchedules.find(user.id, scheduleId)
            ?: return call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Schedule not found"))
        if (found.status != PhoneScheduleStatus.SCHEDULED) {
            return call.respond(HttpStatusCode.Conflict, ApiError("schedule_not_available", "This schedule has already been used"))
        }
        found
    }
    val resume = request.resumeId?.let { resumeId ->
        services.resumes.find(user.id, resumeId)
            ?: return call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
    }

    val role = QuestionGenerator.normalizeRole(request.jobRole?.takeIf { it.isNotBlank() } ?: resume?.jobRole)
    val questions = customQuestions ?: run {
        val generator = services.generator
            ?: return call.respond(HttpStatusCode.ServiceUnavailable, ApiError("ai_unconfigured", "AI provider is not configured"))
        try {
            generator.baseQuestions(checkNotNull(resume).id, resume.text, role, request.questionCount, phone = mode == InterviewMode.PHONE)
        } catch (e: AiUnavailableException) {
            return call.respond(HttpStatusCode.ServiceUnavailable, ApiError("ai_unavailable", "AI providers are unavailable right now"))
        }
    }
    // 같은 예약으로 동시에 두 번 시작해도 하나만 성공한다. 먼저 세션을 만들고 예약을 점유해 본다.
    val session = services.sessions.create(user.id, resume?.id, role, mode, request.followUp)
    if (schedule != null && !services.phoneSchedules.markStarted(schedule.id, session.id)) {
        services.sessions.delete(user.id, session.id)
        return call.respond(HttpStatusCode.Conflict, ApiError("schedule_not_available", "This schedule has already been used"))
    }
    services.questions.addBase(session.id, questions)
    call.respond(HttpStatusCode.Created, session)
}
