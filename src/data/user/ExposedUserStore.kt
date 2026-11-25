package moe.misakachan.chapssalddeok.data.user

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.user.ProfileUpdate
import moe.misakachan.chapssalddeok.domain.user.User
import moe.misakachan.chapssalddeok.domain.user.UserStore
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

object Users : Table("$APP_SCHEMA.users") {
    val id = varchar("id", 36)
    val firebaseUid = varchar("firebase_uid", 128)
    val email = varchar("email", 320).nullable()
    val displayName = varchar("display_name", 200).nullable()
    val jobRole = varchar("job_role", 100).nullable()
    val careerLevel = varchar("career_level", 50).nullable()
    val jobStatus = varchar("job_status", 50).nullable()
    override val primaryKey = PrimaryKey(id)
}

class ExposedUserStore(private val database: Database) : UserStore {
    override suspend fun upsertByFirebaseUid(uid: String, email: String?, displayName: String?): User =
        withContext(Dispatchers.IO) {
            transaction(database) { findByUid(uid) } ?: try {
                val id = UUID.randomUUID().toString()
                transaction(database) {
                    Users.insert {
                        it[Users.id] = id
                        it[firebaseUid] = uid
                        it[Users.email] = email
                        it[Users.displayName] = displayName
                    }
                }
                User(id, email, displayName)
            } catch (e: Exception) {
                // 동시 요청이 먼저 만든 경우(유니크 위반)를 대비해 새 트랜잭션에서 다시 조회한다.
                transaction(database) { findByUid(uid) } ?: throw e
            }
        }

    override suspend fun updateProfile(id: String, update: ProfileUpdate): User = withContext(Dispatchers.IO) {
        transaction(database) {
            if (update != ProfileUpdate()) Users.update({ Users.id eq id }) {
                update.displayName?.let { v -> it[displayName] = v.ifEmpty { null } }
                update.email?.let { v -> it[email] = v.ifEmpty { null } }
                update.jobRole?.let { v -> it[jobRole] = v.ifEmpty { null } }
                update.careerLevel?.let { v -> it[careerLevel] = v.ifEmpty { null } }
                update.jobStatus?.let { v -> it[jobStatus] = v.ifEmpty { null } }
            }
            Users.selectAll().where { Users.id eq id }.single().toUser()
        }
    }

    private fun findByUid(uid: String): User? =
        Users.selectAll().where { Users.firebaseUid eq uid }.singleOrNull()?.toUser()

    private fun ResultRow.toUser() = User(
        this[Users.id], this[Users.email], this[Users.displayName],
        this[Users.jobRole], this[Users.careerLevel], this[Users.jobStatus],
    )
}
