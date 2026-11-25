package moe.misakachan.chapssalddeok.data.interview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionStore
import moe.misakachan.chapssalddeok.domain.interview.InterviewStatus
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

object InterviewSessions : Table("$APP_SCHEMA.interview_sessions") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36)
    val resumeId = varchar("resume_id", 36).nullable()
    val jobRole = varchar("job_role", 100).nullable()
    val mode = varchar("mode", 16)
    val status = varchar("status", 32)
    val followUp = bool("follow_up").default(true)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(id)
}

class ExposedInterviewSessionStore(private val database: Database) : InterviewSessionStore {
    override suspend fun create(userId: String, resumeId: String?, jobRole: String?, mode: String, followUp: Boolean): InterviewSession =
        withContext(Dispatchers.IO) {
            val session = InterviewSession(UUID.randomUUID().toString(), InterviewStatus.CREATED, resumeId, jobRole, mode, followUp)
            transaction(database) {
                InterviewSessions.insert {
                    it[id] = session.id
                    it[InterviewSessions.userId] = userId
                    it[InterviewSessions.resumeId] = resumeId
                    it[InterviewSessions.jobRole] = jobRole
                    it[InterviewSessions.mode] = mode
                    it[status] = session.status
                    it[InterviewSessions.followUp] = followUp
                }
            }
            session
        }

    override suspend fun find(userId: String, id: String): InterviewSession? = withContext(Dispatchers.IO) {
        transaction(database) {
            InterviewSessions.selectAll()
                .where { (InterviewSessions.id eq id) and (InterviewSessions.userId eq userId) }
                .singleOrNull()?.toSession()
        }
    }

    override suspend fun updateStatus(id: String, status: String) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                InterviewSessions.update({ InterviewSessions.id eq id }) {
                    it[InterviewSessions.status] = status
                }
            }
        }
    }

    override suspend fun delete(userId: String, id: String): Boolean = withContext(Dispatchers.IO) {
        transaction(database) {
            InterviewSessions.deleteWhere { (InterviewSessions.id eq id) and (InterviewSessions.userId eq userId) } > 0
        }
    }

    private fun ResultRow.toSession() = InterviewSession(
        this[InterviewSessions.id], this[InterviewSessions.status], this[InterviewSessions.resumeId],
        this[InterviewSessions.jobRole], this[InterviewSessions.mode], this[InterviewSessions.followUp],
    )
}
