package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.interview.InterviewStatus
import moe.misakachan.chapssalddeok.domain.interview.StoredAnswer
import moe.misakachan.chapssalddeok.domain.report.QuestionRating
import moe.misakachan.chapssalddeok.domain.report.HistoryItem
import moe.misakachan.chapssalddeok.domain.report.MetricNames
import moe.misakachan.chapssalddeok.domain.report.NoAnswersException
import moe.misakachan.chapssalddeok.domain.report.Report
import moe.misakachan.chapssalddeok.domain.report.Verdict

@Serializable
data class MetricResponse(val value: Double, val unit: String? = null)

@Serializable
data class ReportResponse(
    val id: String,
    val sessionId: String,
    /** `PASS`(찹쌀떡) 또는 `FAIL`(미역국). */
    val verdict: String,
    val verdictLabel: String,
    val overallScore: Int,
    val summary: String? = null,
    val strengths: List<String>,
    val improvements: List<String>,
    /** false면 AI 내용 평가 없이 말하기·태도 점수만 반영한 리포트다. */
    val contentEvaluated: Boolean,
    val metrics: Map<String, MetricResponse>,
    val createdAt: String,
    /** 다음 연습 목표 한 문장. 내용 평가가 없으면 null. */
    val nextGoal: String? = null,
    /** 답변한 질문을 출제 순서대로. 평가 필드는 내용 평가가 없으면 null. */
    val questions: List<ReportQuestionResponse> = emptyList(),
)

@Serializable
data class ReportQuestionResponse(
    val questionId: String,
    /** 기본 질문 번호(1부터). 꼬리질문은 부모와 같다. */
    val number: Int,
    /** 0이면 기본 질문, 1~2면 꼬리질문. */
    val depth: Int,
    val question: String,
    /** 답변 STT 전사문. */
    val answer: String,
    val durationMs: Int? = null,
    /** `GOOD` · `FAIR` · `NEEDS_WORK`. */
    val rating: String? = null,
    val ratingLabel: String? = null,
    val strength: String? = null,
    val improvement: String? = null,
)

@Serializable
data class HistoryItemResponse(
    val sessionId: String,
    val createdAt: String,
    val jobRole: String? = null,
    val mode: String,
    val status: String,
    val verdict: String? = null,
    val verdictLabel: String? = null,
    val overallScore: Int? = null,
    val metrics: Map<String, Double>,
)

private fun Report.toResponse(answers: List<StoredAnswer>): ReportResponse {
    val feedback = questionFeedback.associateBy { it.questionId }
    return toResponse().copy(
        questions = answers.map { a ->
            val f = feedback[a.questionId]
            ReportQuestionResponse(
                questionId = a.questionId,
                number = a.number,
                depth = a.depth,
                question = a.question,
                answer = a.transcript,
                durationMs = a.durationMs,
                rating = f?.rating,
                ratingLabel = f?.rating?.let { QuestionRating.label(it) },
                strength = f?.strength,
                improvement = f?.improvement,
            )
        },
    )
}

private fun Report.toResponse() = ReportResponse(
    id = id,
    sessionId = sessionId,
    verdict = verdict,
    verdictLabel = Verdict.label(verdict),
    overallScore = overallScore,
    summary = summary,
    strengths = strengths,
    improvements = improvements,
    contentEvaluated = MetricNames.SCORE_CONTENT in metrics,
    metrics = metrics.mapValues { MetricResponse(it.value.value, it.value.unit) },
    createdAt = createdAt,
    nextGoal = nextGoal,
)

private fun HistoryItem.toResponse() = HistoryItemResponse(
    sessionId, createdAt, jobRole, mode, status, verdict, verdict?.let { Verdict.label(it) }, overallScore, metrics,
)

private const val DEFAULT_HISTORY = 30
private const val MAX_HISTORY = 100

/** `/api/v1/interviews` 아래에 붙는 이력·리포트 경로. */
internal fun Route.reportRoutes(services: ApiServices) {
    get {
        val user = call.currentUser(services.users)
        val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: DEFAULT_HISTORY).coerceIn(1, MAX_HISTORY)
        call.respond(services.reports.store.history(user.id, limit).map { it.toResponse() })
    }
    get("/{id}/report") {
        val user = call.currentUser(services.users)
        val session = services.sessions.find(user.id, call.parameters["id"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Interview session not found"))
        val report = services.reports.store.find(session.id)
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("report_not_found", "The report has not been created yet"))
        call.respond(report.toResponse(services.questions.answers(session.id)))
    }
    post("/{id}/report") {
        val user = call.currentUser(services.users)
        val session = services.sessions.find(user.id, call.parameters["id"].orEmpty())
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Interview session not found"))
        services.reports.store.find(session.id)?.let {
            return@post call.respond(HttpStatusCode.OK, it.toResponse(services.questions.answers(session.id)))
        }
        if (session.status != InterviewStatus.FINISHED) {
            return@post call.respond(HttpStatusCode.Conflict, ApiError("not_finished", "The interview is not finished yet"))
        }
        val partial = call.request.queryParameters["partial"] == "true"
        try {
            val report = services.reports.generate(session, partial)
            call.respond(HttpStatusCode.Created, report.toResponse(services.questions.answers(session.id)))
        } catch (e: NoAnswersException) {
            call.respond(HttpStatusCode.UnprocessableEntity, ApiError("no_answers", "The interview has no answers to report on"))
        } catch (e: AiUnavailableException) {
            call.respond(HttpStatusCode.ServiceUnavailable, ApiError("ai_unavailable", "Evaluation is unavailable right now. Try again later or use partial=true."))
        }
    }
}
