package moe.misakachan.chapssalddeok.data.interview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession
import moe.misakachan.chapssalddeok.domain.interview.InterviewSessionStore
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID

object InterviewSessions : Table("$APP_SCHEMA.interview_sessions") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36)
    val status = varchar("status", 32)
    override val primaryKey = PrimaryKey(id)
}

class ExposedInterviewSessionStore(private val database: Database) : InterviewSessionStore {
    override suspend fun create(userId: String): InterviewSession = withContext(Dispatchers.IO) {
        val session = InterviewSession(UUID.randomUUID().toString())
        transaction(database) {
            InterviewSessions.insert {
                it[id] = session.id
                it[InterviewSessions.userId] = userId
                it[status] = session.status
            }
        }
        session
    }

    override suspend fun find(userId: String, id: String): InterviewSession? = withContext(Dispatchers.IO) {
        transaction(database) {
            InterviewSessions.selectAll()
                .where { (InterviewSessions.id eq id) and (InterviewSessions.userId eq userId) }
                .singleOrNull()
                ?.let { InterviewSession(it[InterviewSessions.id], it[InterviewSessions.status]) }
        }
    }
}
