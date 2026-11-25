package moe.misakachan.chapssalddeok.data.interview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.interview.InterviewQuestion
import moe.misakachan.chapssalddeok.domain.interview.InterviewQuestionStore
import moe.misakachan.chapssalddeok.domain.interview.StoredAnswer
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID

object Questions : Table("$APP_SCHEMA.questions") {
    val id = varchar("id", 36)
    val sessionId = varchar("session_id", 36)
    val seq = integer("seq")
    val depth = integer("follow_up_depth")
    val parentQuestionId = varchar("parent_question_id", 36).nullable()
    val text = text("text")
    override val primaryKey = PrimaryKey(id)
}

object Answers : Table("$APP_SCHEMA.answers") {
    val id = varchar("id", 36)
    val questionId = varchar("question_id", 36)
    val transcript = text("transcript")
    val durationMs = integer("duration_ms").nullable()
    override val primaryKey = PrimaryKey(id)
}

class ExposedInterviewQuestionStore(private val database: Database) : InterviewQuestionStore {
    override suspend fun addBase(sessionId: String, texts: List<String>) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                texts.forEachIndexed { index, question ->
                    Questions.insert {
                        it[id] = UUID.randomUUID().toString()
                        it[Questions.sessionId] = sessionId
                        it[seq] = (index + 1) * 10
                        it[depth] = 0
                        it[text] = question
                    }
                }
            }
        }
    }

    override suspend fun addFollowUp(sessionId: String, parent: InterviewQuestion, text: String): InterviewQuestion =
        withContext(Dispatchers.IO) {
            val created = InterviewQuestion(UUID.randomUUID().toString(), parent.seq + 1, parent.depth + 1, text, answered = false)
            transaction(database) {
                Questions.insert {
                    it[id] = created.id
                    it[Questions.sessionId] = sessionId
                    it[seq] = created.seq
                    it[depth] = created.depth
                    it[parentQuestionId] = parent.id
                    it[Questions.text] = text
                }
            }
            created
        }

    override suspend fun list(sessionId: String): List<InterviewQuestion> = withContext(Dispatchers.IO) {
        transaction(database) {
            val rows = Questions.selectAll().where { Questions.sessionId eq sessionId }
                .orderBy(Questions.seq, SortOrder.ASC).toList()
            val answered = if (rows.isEmpty()) emptySet() else
                Answers.selectAll().where { Answers.questionId inList rows.map { it[Questions.id] } }
                    .map { it[Answers.questionId] }.toHashSet()
            rows.map { InterviewQuestion(it[Questions.id], it[Questions.seq], it[Questions.depth], it[Questions.text], it[Questions.id] in answered) }
        }
    }

    override suspend fun saveAnswer(questionId: String, transcript: String, durationMs: Int?) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                Answers.insert {
                    it[id] = UUID.randomUUID().toString()
                    it[Answers.questionId] = questionId
                    it[Answers.transcript] = transcript
                    it[Answers.durationMs] = durationMs
                }
            }
        }
    }

    override suspend fun answers(sessionId: String): List<StoredAnswer> = withContext(Dispatchers.IO) {
        transaction(database) {
            Questions.join(Answers, JoinType.INNER, Questions.id, Answers.questionId)
                .selectAll().where { Questions.sessionId eq sessionId }
                .orderBy(Questions.seq, SortOrder.ASC)
                .map {
                    StoredAnswer(it[Questions.id], it[Questions.seq], it[Questions.depth], it[Questions.text], it[Answers.transcript], it[Answers.durationMs])
                }
        }
    }

    override suspend fun transcriptOf(questionId: String): String? = withContext(Dispatchers.IO) {
        transaction(database) {
            Answers.selectAll().where { Answers.questionId eq questionId }.singleOrNull()?.get(Answers.transcript)
        }
    }
}
