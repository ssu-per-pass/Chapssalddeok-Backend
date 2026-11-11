package moe.misakachan.chapssalddeok.domain.report

data class ReportMetric(val value: Double, val unit: String?)

data class NewReport(
    val sessionId: String,
    val verdict: String,
    val overallScore: Int,
    val summary: String?,
    val strengths: List<String>,
    val improvements: List<String>,
    val metrics: Map<String, ReportMetric>,
)

data class Report(
    val id: String,
    val sessionId: String,
    val verdict: String,
    val overallScore: Int,
    val summary: String?,
    val strengths: List<String>,
    val improvements: List<String>,
    val metrics: Map<String, ReportMetric>,
    val createdAt: String,
)

/** 면접 이력 한 줄. 리포트가 아직 없으면 verdict·overallScore는 null이다. 그래프용으로 지표 값만 담는다. */
data class HistoryItem(
    val sessionId: String,
    val createdAt: String,
    val jobRole: String?,
    val mode: String,
    val status: String,
    val verdict: String?,
    val overallScore: Int?,
    val metrics: Map<String, Double>,
)

interface ReportStore {
    /** 다른 사용자의 세션 리포트는 호출하는 쪽에서 세션 소유를 확인한 뒤에 조회한다. */
    suspend fun find(sessionId: String): Report?

    /** 같은 세션의 리포트가 이미 있으면 새로 만들지 않고 기존 것을 돌려준다. */
    suspend fun save(report: NewReport): Report

    /** 최신순. */
    suspend fun history(userId: String, limit: Int): List<HistoryItem>
}

/** 기기에서 측정한 질문별 자세·시선 지표(0.0~1.0). */
interface ClientMetricsStore {
    /** null인 값은 기존 값을 유지한다. */
    suspend fun save(questionId: String, posture: Double?, gazeFrontRatio: Double?)

    /** 세션 전체 평균. 보고된 값이 없으면 null. */
    suspend fun averageFor(sessionId: String): NonVerbalMetrics
}
