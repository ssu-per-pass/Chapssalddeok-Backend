package moe.misakachan.chapssalddeok.data.resume

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.resume.ResumeDetail
import moe.misakachan.chapssalddeok.domain.resume.ResumeStore
import moe.misakachan.chapssalddeok.domain.resume.ResumeSummary
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp
import java.util.UUID

object Resumes : Table("$APP_SCHEMA.resumes") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36)
    val fileName = varchar("file_name", 255)
    val extractedText = text("extracted_text")
    val jobRole = varchar("job_role", 100).nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(id)
}

class ExposedResumeStore(private val database: Database) : ResumeStore {
    override suspend fun create(userId: String, fileName: String, text: String, maxPerUser: Int, jobRole: String?): ResumeSummary? =
        withContext(Dispatchers.IO) {
            transaction(database) {
                val count = Resumes.selectAll().where { Resumes.userId eq userId }.count()
                if (count >= maxPerUser) return@transaction null
                val id = UUID.randomUUID().toString()
                Resumes.insert {
                    it[Resumes.id] = id
                    it[Resumes.userId] = userId
                    it[Resumes.fileName] = fileName
                    it[extractedText] = text
                    it[Resumes.jobRole] = jobRole
                }
                Resumes.selectAll().where { Resumes.id eq id }.single().toSummary()
            }
        }

    override suspend fun list(userId: String): List<ResumeSummary> = withContext(Dispatchers.IO) {
        transaction(database) {
            Resumes.selectAll().where { Resumes.userId eq userId }
                .orderBy(Resumes.createdAt, SortOrder.DESC)
                .map { it.toSummary() }
        }
    }

    override suspend fun find(userId: String, id: String): ResumeDetail? = withContext(Dispatchers.IO) {
        transaction(database) {
            Resumes.selectAll().where { (Resumes.id eq id) and (Resumes.userId eq userId) }
                .singleOrNull()?.toDetail()
        }
    }

    override suspend fun delete(userId: String, id: String): Boolean = withContext(Dispatchers.IO) {
        transaction(database) {
            Resumes.deleteWhere { (Resumes.id eq id) and (Resumes.userId eq userId) } > 0
        }
    }

    override suspend fun updateJobRole(userId: String, id: String, jobRole: String?): ResumeSummary? = withContext(Dispatchers.IO) {
        transaction(database) {
            val updated = Resumes.update({ (Resumes.id eq id) and (Resumes.userId eq userId) }) { it[Resumes.jobRole] = jobRole }
            if (updated == 0) return@transaction null
            Resumes.selectAll().where { Resumes.id eq id }.single().toSummary()
        }
    }

    private fun ResultRow.toSummary() = ResumeSummary(
        this[Resumes.id], this[Resumes.fileName], this[Resumes.extractedText].length, this[Resumes.createdAt].toString(),
        this[Resumes.jobRole],
    )

    private fun ResultRow.toDetail() = ResumeDetail(
        this[Resumes.id], this[Resumes.fileName], this[Resumes.extractedText].length,
        this[Resumes.createdAt].toString(), this[Resumes.extractedText], this[Resumes.jobRole],
    )
}
