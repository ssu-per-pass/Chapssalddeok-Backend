package moe.misakachan.chapssalddeok.data.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.phone.PhoneSchedule
import moe.misakachan.chapssalddeok.domain.phone.PhoneScheduleStatus
import moe.misakachan.chapssalddeok.domain.phone.PhoneScheduleStore
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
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
import java.time.Instant
import java.util.UUID

object PhoneSchedules : Table("$APP_SCHEMA.phone_schedules") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36)
    val resumeId = varchar("resume_id", 36).nullable()
    val jobRole = varchar("job_role", 100).nullable()
    val scheduledAt = timestamp("scheduled_at")
    val status = varchar("status", 16)
    val sessionId = varchar("session_id", 36).nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(id)
}

class ExposedPhoneScheduleStore(private val database: Database) : PhoneScheduleStore {
    override suspend fun create(userId: String, resumeId: String, jobRole: String?, scheduledAt: Instant): PhoneSchedule =
        withContext(Dispatchers.IO) {
            val schedule = PhoneSchedule(UUID.randomUUID().toString(), resumeId, jobRole, scheduledAt.toString(), PhoneScheduleStatus.SCHEDULED)
            transaction(database) {
                PhoneSchedules.insert {
                    it[id] = schedule.id
                    it[PhoneSchedules.userId] = userId
                    it[PhoneSchedules.resumeId] = resumeId
                    it[PhoneSchedules.jobRole] = jobRole
                    it[PhoneSchedules.scheduledAt] = scheduledAt
                    it[status] = schedule.status
                }
            }
            schedule
        }

    override suspend fun list(userId: String, status: String?): List<PhoneSchedule> = withContext(Dispatchers.IO) {
        transaction(database) {
            PhoneSchedules.selectAll()
                .where { if (status == null) PhoneSchedules.userId eq userId else (PhoneSchedules.userId eq userId) and (PhoneSchedules.status eq status) }
                .orderBy(PhoneSchedules.scheduledAt, SortOrder.ASC)
                .map { it.toSchedule() }
        }
    }

    override suspend fun find(userId: String, id: String): PhoneSchedule? = withContext(Dispatchers.IO) {
        transaction(database) {
            PhoneSchedules.selectAll().where { (PhoneSchedules.id eq id) and (PhoneSchedules.userId eq userId) }
                .singleOrNull()?.toSchedule()
        }
    }

    override suspend fun delete(userId: String, id: String): Boolean = withContext(Dispatchers.IO) {
        transaction(database) {
            PhoneSchedules.deleteWhere { (PhoneSchedules.id eq id) and (PhoneSchedules.userId eq userId) } > 0
        }
    }

    override suspend fun countScheduled(userId: String): Int = withContext(Dispatchers.IO) {
        transaction(database) {
            PhoneSchedules.selectAll()
                .where { (PhoneSchedules.userId eq userId) and (PhoneSchedules.status eq PhoneScheduleStatus.SCHEDULED) }
                .count().toInt()
        }
    }

    override suspend fun markStarted(id: String, sessionId: String): Boolean = withContext(Dispatchers.IO) {
        transaction(database) {
            PhoneSchedules.update({ (PhoneSchedules.id eq id) and (PhoneSchedules.status eq PhoneScheduleStatus.SCHEDULED) }) {
                it[status] = PhoneScheduleStatus.STARTED
                it[PhoneSchedules.sessionId] = sessionId
            } > 0
        }
    }

    private fun ResultRow.toSchedule() = PhoneSchedule(
        this[PhoneSchedules.id], this[PhoneSchedules.resumeId], this[PhoneSchedules.jobRole],
        this[PhoneSchedules.scheduledAt].toString(), this[PhoneSchedules.status], this[PhoneSchedules.sessionId],
    )
}
