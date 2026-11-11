package moe.misakachan.chapssalddeok.domain.user

import kotlinx.serialization.Serializable

@Serializable
data class User(val id: String, val email: String? = null, val displayName: String? = null)

interface UserStore {
    /** Firebase uid로 사용자를 찾고, 없으면 만든다. */
    suspend fun upsertByFirebaseUid(uid: String, email: String?, displayName: String?): User
}
