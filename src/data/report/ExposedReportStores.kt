package moe.misakachan.chapssalddeok.data.report

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.data.interview.Questions
import moe.misakachan.chapssalddeok.data.interview.InterviewSessions
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.report.ClientMetricsStore
import moe.misakachan.chapssalddeok.domain.report.HistoryItem
import moe.misakachan.chapssalddeok.domain.report.NewReport
import moe.misakachan.chapssalddeok.domain.report.NonVerbalMetrics
import moe.misakachan.chapssalddeok.domain.report.QuestionFeedback
import moe.misakachan.chapssalddeok.domain.report.Report
import moe.misakachan.chapssalddeok.domain.report.ReportMetric
import moe.misakachan.chapssalddeok.domain.report.ReportStore
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

object Reports : Table("$APP_SCHEMA.reports") {
    val id = varchar("id", 36)
    val sessionId = varchar("session_id", 36)
    val verdict = varchar("verdict", 16)
    val summary = text("summary").nullable()
    val overallScore = integer("overall_score").nullable()
    val strengths = text("strengths").nullable()
    val improvements = text("improvements").nullable()
    val nextGoal = text("next_goal").nullable()
    val questionFeedback = text("question_feedback").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(id)
}

object ReportMetrics : Table("$APP_SCHEMA.report_metrics") {
    val id = varchar("id", 36)
    val reportId = varchar("report_id", 36)
    val metric = varchar("metric", 32)
    val value = double("metric_value")
    val unit = varchar("unit", 16).nullable()
    override val primaryKey = PrimaryKey(id)
}

object QuestionMetrics : Table("$APP_SCHEMA.question_metrics") {
    val questionId = varchar("question_id", 36)
    val posture = double("posture").nullable()
    val gazeFrontRatio = double("gaze_front_ratio").nullable()
    override val primaryKey = PrimaryKey(questionId)
}

private val listJson = Json
private val stringList = ListSerializer(String.serializer())

private fun encode(values: List<String>) = listJson.encodeToString(stringList, values)

private fun decode(text: String?): List<String> =
    if (text.isNullOrBlank()) emptyList() else runCatching { listJson.decodeFromString(stringList, text) }.getOrDefault(emptyList())

private val feedbackList = ListSerializer(QuestionFeedback.serializer())

private fun decodeFeedback(text: String?): List<QuestionFeedback> =
    if (text.isNullOrBlank()) emptyList() else runCatching { listJson.decodeFromString(feedbackList, text) }.getOrDefault(emptyList())

class ExposedReportStore(private val database: Database) : ReportStore {
    override suspend fun find(sessionId: String): Report? = withContext(Dispatchers.IO) {
        transaction(database) { findIn(sessionId) }
    }

    override suspend fun save(report: NewReport): Report = withContext(Dispatchers.IO) {
        transaction(database) {
            findIn(report.sessionId)?.let { return@transaction it }
            val reportId = UUID.randomUUID().toString()
            Reports.insert {
                it[id] = reportId
                it[sessionId] = report.sessionId
                it[verdict] = report.verdict
                it[summary] = report.summary
                it[overallScore] = report.overallScore
                it[strengths] = encode(report.strengths)
                it[improvements] = encode(report.improvements)
                it[nextGoal] = report.nextGoal
                it[questionFeedback] = listJson.encodeToString(feedbackList, report.questionFeedback)
            }
            for ((name, metric) in report.metrics) {
                ReportMetrics.insert {
                    it[id] = UUID.randomUUID().toString()
                    it[ReportMetrics.reportId] = reportId
                    it[ReportMetrics.metric] = name
                    it[value] = metric.value
                    it[unit] = metric.unit
                }
            }
            checkNotNull(findIn(report.sessionId))
        }
    }

    override suspend fun history(userId: String, limit: Int): List<HistoryItem> = withContext(Dispatchers.IO) {
        transaction(database) {
            val rows = InterviewSessions.join(Reports, JoinType.LEFT, InterviewSessions.id, Reports.sessionId)
                .selectAll().where { InterviewSessions.userId eq userId }
                .orderBy(InterviewSessions.createdAt, SortOrder.DESC)
                .limit(limit)
                .toList()
            val reportIds = rows.mapNotNull { it.getOrNull(Reports.id) }
            val metricsByReport = if (reportIds.isEmpty()) emptyMap() else
                ReportMetrics.selectAll().where { ReportMetrics.reportId inList reportIds }
                    .groupBy({ it[ReportMetrics.reportId] }, { it[ReportMetrics.metric] to it[ReportMetrics.value] })
            rows.map { row ->
                val reportId = row.getOrNull(Reports.id)
                HistoryItem(
                    sessionId = row[InterviewSessions.id],
                    createdAt = row[InterviewSessions.createdAt].toString(),
                    jobRole = row[InterviewSessions.jobRole],
                    mode = row[InterviewSessions.mode],
                    status = row[InterviewSessions.status],
                    verdict = row.getOrNull(Reports.verdict),
                    overallScore = row.getOrNull(Reports.overallScore),
                    metrics = reportId?.let { metricsByReport[it] }.orEmpty().toMap(),
                )
            }
        }
    }

    private fun findIn(sessionId: String): Report? {
        val row = Reports.selectAll().where { Reports.sessionId eq sessionId }.singleOrNull() ?: return null
        val metrics = ReportMetrics.selectAll().where { ReportMetrics.reportId eq row[Reports.id] }
            .associate { it[ReportMetrics.metric] to ReportMetric(it[ReportMetrics.value], it[ReportMetrics.unit]) }
        return row.toReport(metrics)
    }

    private fun ResultRow.toReport(metrics: Map<String, ReportMetric>) = Report(
        id = this[Reports.id],
        sessionId = this[Reports.sessionId],
        verdict = this[Reports.verdict],
        overallScore = this[Reports.overallScore] ?: 0,
        summary = this[Reports.summary],
        strengths = decode(this[Reports.strengths]),
        improvements = decode(this[Reports.improvements]),
        metrics = metrics,
        createdAt = this[Reports.createdAt].toString(),
        nextGoal = this[Reports.nextGoal],
        questionFeedback = decodeFeedback(this[Reports.questionFeedback]),
    )
}

class ExposedClientMetricsStore(private val database: Database) : ClientMetricsStore {
    override suspend fun save(questionId: String, posture: Double?, gazeFrontRatio: Double?) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                val existing = QuestionMetrics.selectAll().where { QuestionMetrics.questionId eq questionId }.singleOrNull()
                if (existing == null) {
                    QuestionMetrics.insert {
                        it[QuestionMetrics.questionId] = questionId
                        it[QuestionMetrics.posture] = posture?.coerceIn(0.0, 1.0)
                        it[QuestionMetrics.gazeFrontRatio] = gazeFrontRatio?.coerceIn(0.0, 1.0)
                    }
                } else {
                    QuestionMetrics.update({ QuestionMetrics.questionId eq questionId }) {
                        it[QuestionMetrics.posture] = posture?.coerceIn(0.0, 1.0) ?: existing[QuestionMetrics.posture]
                        it[QuestionMetrics.gazeFrontRatio] = gazeFrontRatio?.coerceIn(0.0, 1.0) ?: existing[QuestionMetrics.gazeFrontRatio]
                    }
                }
            }
        }
    }

    override suspend fun averageFor(sessionId: String): NonVerbalMetrics = withContext(Dispatchers.IO) {
        transaction(database) {
            val rows = QuestionMetrics.join(Questions, JoinType.INNER, QuestionMetrics.questionId, Questions.id)
                .selectAll().where { Questions.sessionId eq sessionId }.toList()
            NonVerbalMetrics(
                posture = rows.mapNotNull { it[QuestionMetrics.posture] }.averageOrNull(),
                gazeFrontRatio = rows.mapNotNull { it[QuestionMetrics.gazeFrontRatio] }.averageOrNull(),
            )
        }
    }

    private fun List<Double>.averageOrNull() = if (isEmpty()) null else average()
}
