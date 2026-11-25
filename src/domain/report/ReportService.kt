package moe.misakachan.chapssalddeok.domain.report

import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.interview.InterviewQuestionStore
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession

/** 답변이 하나도 없어서 리포트를 만들 수 없다. */
class NoAnswersException : RuntimeException("The interview has no answers")

/** 리포트 지표 이름. 앱 그래프와 이력 API가 같은 키를 쓴다. */
object MetricNames {
    const val SPEECH_RATE = "speech_rate_spm"
    const val FILLER_COUNT = "filler_count"
    const val FILLER_PER_MINUTE = "filler_per_min"
    const val REPETITION_COUNT = "repetition_count"
    const val INFORMAL_COUNT = "informal_count"
    const val POSTURE = "posture_ratio"
    const val GAZE = "gaze_front_ratio"
    const val SCORE_SPEECH = "score_speech"
    const val SCORE_NONVERBAL = "score_nonverbal"
    const val SCORE_CONTENT = "score_content"

    fun ncs(competency: NcsCompetency) = "ncs_${competency.key}"
}

class ReportService(
    private val questions: InterviewQuestionStore,
    private val clientMetrics: ClientMetricsStore,
    val store: ReportStore,
    /** AI 키가 없으면 null. */
    private val evaluator: AnswerEvaluator?,
) {
    /**
     * 면접의 리포트를 만들어 저장한다. 이미 있으면 그대로 돌려준다.
     * 내용 평가에 쓸 AI를 쓸 수 없으면 [AiUnavailableException]을 던진다. [allowPartial]이면 내용 평가 없이
     * 말하기·태도 점수만으로 만든다.
     */
    suspend fun generate(session: InterviewSession, allowPartial: Boolean = false): Report {
        store.find(session.id)?.let { return it }
        val answers = questions.answers(session.id)
        if (answers.isEmpty()) throw NoAnswersException()

        val speech = SpeechAnalyzer.analyze(answers.map { AnswerSample(it.transcript, it.durationMs) })
        val nonVerbal = clientMetrics.averageFor(session.id)
        val evaluation = evaluate(session, answers.map { QaPair(it.question, it.transcript, it.depth > 0) }, allowPartial)
        val scores = ReportScoring.score(speech, nonVerbal, evaluation?.average)

        val metrics = buildMap<String, ReportMetric> {
            put(MetricNames.SPEECH_RATE, speech.speechRateSpm, "spm")
            put(MetricNames.FILLER_COUNT, speech.fillerCount.toDouble(), "count")
            put(MetricNames.FILLER_PER_MINUTE, speech.fillerPerMinute, "per_min")
            put(MetricNames.REPETITION_COUNT, speech.repetitionCount.toDouble(), "count")
            put(MetricNames.INFORMAL_COUNT, speech.informalCount.toDouble(), "count")
            put(MetricNames.POSTURE, nonVerbal.posture, "ratio")
            put(MetricNames.GAZE, nonVerbal.gazeFrontRatio, "ratio")
            put(MetricNames.SCORE_SPEECH, scores.speech.toDouble(), "score")
            put(MetricNames.SCORE_NONVERBAL, scores.nonVerbal?.toDouble(), "score")
            put(MetricNames.SCORE_CONTENT, scores.content?.toDouble(), "score")
            evaluation?.scores?.forEach { (competency, value) -> put(MetricNames.ncs(competency), value.toDouble(), "score") }
        }
        return store.save(
            NewReport(
                sessionId = session.id,
                verdict = scores.verdict,
                overallScore = scores.overall,
                summary = evaluation?.summary ?: PARTIAL_SUMMARY,
                strengths = evaluation?.strengths.orEmpty(),
                improvements = evaluation?.improvements.orEmpty(),
                metrics = metrics,
                nextGoal = evaluation?.nextGoal,
                questionFeedback = evaluation?.answers.orEmpty().map {
                    QuestionFeedback(answers[it.index].questionId, it.rating, it.strength, it.improvement)
                },
            ),
        )
    }

    private suspend fun evaluate(session: InterviewSession, pairs: List<QaPair>, allowPartial: Boolean): ContentEvaluation? {
        val evaluator = evaluator ?: if (allowPartial) return null else throw AiUnavailableException("AI evaluation is not configured")
        return try {
            evaluator.evaluate(session.jobRole, pairs)
        } catch (e: AiUnavailableException) {
            if (allowPartial) null else throw e
        }
    }

    private fun MutableMap<String, ReportMetric>.put(name: String, value: Double?, unit: String) {
        if (value != null && value.isFinite()) put(name, ReportMetric(value, unit))
    }

    companion object {
        const val PARTIAL_SUMMARY = "내용 평가 없이 말하기와 태도 점수만으로 만든 리포트입니다."
    }
}
