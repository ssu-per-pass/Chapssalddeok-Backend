package moe.misakachan.chapssalddeok.domain.report

import kotlin.math.roundToInt

/** 합격 판정. 앱에서는 PASS를 "찹쌀떡", FAIL을 "미역국"으로 보여 준다. */
object Verdict {
    const val PASS = "PASS"
    const val FAIL = "FAIL"

    fun label(verdict: String) = if (verdict == PASS) "찹쌀떡" else "미역국"
}

/** 기기에서 측정한 비언어 지표의 평균. 값은 0.0~1.0 비율이다. */
data class NonVerbalMetrics(val posture: Double?, val gazeFrontRatio: Double?)

data class ReportScores(
    val speech: Int,
    val nonVerbal: Int?,
    val content: Int?,
    val overall: Int,
    val verdict: String,
)

object ReportScoring {
    const val PASS_THRESHOLD = 60

    private const val CONTENT_WEIGHT = 0.6
    private const val SPEECH_WEIGHT = 0.25
    private const val NONVERBAL_WEIGHT = 0.15

    /** 면접 답변으로 무난한 말 속도(분당 음절). 이 범위 밖이면 벗어난 만큼 감점한다. */
    private const val RATE_MIN = 250.0
    private const val RATE_MAX = 400.0

    fun speechScore(metrics: SpeechMetrics): Int {
        val ratePenalty = metrics.speechRateSpm?.let { rate ->
            val gap = when {
                rate < RATE_MIN -> RATE_MIN - rate
                rate > RATE_MAX -> rate - RATE_MAX
                else -> 0.0
            }
            minOf(30.0, gap * 0.3)
        } ?: 0.0
        val fillerPenalty = metrics.fillerPerMinute?.let { minOf(30.0, maxOf(0.0, it - 2.0) * 5) }
            ?: minOf(30.0, maxOf(0, metrics.fillerCount - 3) * 3.0)
        val repetitionPenalty = minOf(15.0, metrics.repetitionCount * 3.0)
        val informalPenalty = minOf(25.0, metrics.informalCount * 5.0)
        return (100 - ratePenalty - fillerPenalty - repetitionPenalty - informalPenalty).coerceIn(0.0, 100.0).roundToInt()
    }

    fun nonVerbalScore(metrics: NonVerbalMetrics): Int? {
        val values = listOfNotNull(metrics.posture, metrics.gazeFrontRatio)
        if (values.isEmpty()) return null
        return (values.average().coerceIn(0.0, 1.0) * 100).roundToInt()
    }

    /** 있는 항목의 가중치만 합쳐 다시 나눈다. 내용 평가가 없으면 말·비언어 점수만으로 판정한다. */
    fun score(speech: SpeechMetrics, nonVerbal: NonVerbalMetrics, content: Int?): ReportScores {
        val speechScore = speechScore(speech)
        val nonVerbalScore = nonVerbalScore(nonVerbal)
        val parts = listOfNotNull(
            content?.let { it to CONTENT_WEIGHT },
            speechScore to SPEECH_WEIGHT,
            nonVerbalScore?.let { it to NONVERBAL_WEIGHT },
        )
        val overall = (parts.sumOf { it.first * it.second } / parts.sumOf { it.second }).roundToInt()
        return ReportScores(
            speech = speechScore,
            nonVerbal = nonVerbalScore,
            content = content,
            overall = overall,
            verdict = if (overall >= PASS_THRESHOLD) Verdict.PASS else Verdict.FAIL,
        )
    }
}
