package moe.misakachan.chapssalddeok.data.interview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.interview.QuestionBankStore
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID

object QuestionBank : Table("$APP_SCHEMA.question_bank") {
    val id = varchar("id", 36)
    val resumeId = varchar("resume_id", 36)
    val jobRole = varchar("job_role", 100)
    val seq = integer("seq")
    val text = text("text")
    override val primaryKey = PrimaryKey(id)
}

class ExposedQuestionBankStore(private val database: Database) : QuestionBankStore {
    override suspend fun find(resumeId: String, jobRole: String): List<String> = withContext(Dispatchers.IO) {
        transaction(database) {
            QuestionBank.selectAll().where { (QuestionBank.resumeId eq resumeId) and (QuestionBank.jobRole eq jobRole) }
                .orderBy(QuestionBank.seq, SortOrder.ASC).map { it[QuestionBank.text] }
        }
    }

    override suspend fun save(resumeId: String, jobRole: String, questions: List<String>) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                QuestionBank.deleteWhere { (QuestionBank.resumeId eq resumeId) and (QuestionBank.jobRole eq jobRole) }
                questions.forEachIndexed { index, question ->
                    QuestionBank.insert {
                        it[id] = UUID.randomUUID().toString()
                        it[QuestionBank.resumeId] = resumeId
                        it[QuestionBank.jobRole] = jobRole
                        it[seq] = index + 1
                        it[text] = question
                    }
                }
            }
        }
    }
}
