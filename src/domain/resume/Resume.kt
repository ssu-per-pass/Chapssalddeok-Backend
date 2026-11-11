package moe.misakachan.chapssalddeok.domain.resume

import kotlinx.serialization.Serializable

@Serializable
data class ResumeSummary(val id: String, val fileName: String, val textLength: Int, val createdAt: String)

@Serializable
data class ResumeDetail(val id: String, val fileName: String, val textLength: Int, val createdAt: String, val text: String)

interface ResumeStore {
    /** 사용자당 [maxPerUser]개를 넘으면 null을 돌려준다. */
    suspend fun create(userId: String, fileName: String, text: String, maxPerUser: Int): ResumeSummary?

    suspend fun list(userId: String): List<ResumeSummary>

    /** 다른 사용자의 이력서는 존재하지 않는 것으로 취급한다. */
    suspend fun find(userId: String, id: String): ResumeDetail?

    suspend fun delete(userId: String, id: String): Boolean
}
