package moe.misakachan.chapssalddeok.data.user

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.user.User
import moe.misakachan.chapssalddeok.domain.user.UserStore
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID

object Users : Table("$APP_SCHEMA.users") {
    val id = varchar("id", 36)
    val firebaseUid = varchar("firebase_uid", 128)
    val email = varchar("email", 320).nullable()
    val displayName = varchar("display_name", 200).nullable()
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

    private fun findByUid(uid: String): User? =
        Users.selectAll().where { Users.firebaseUid eq uid }.singleOrNull()
            ?.let { User(it[Users.id], it[Users.email], it[Users.displayName]) }
}
