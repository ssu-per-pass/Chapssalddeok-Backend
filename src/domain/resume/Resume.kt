package moe.misakachan.chapssalddeok.domain.resume

import kotlinx.serialization.Serializable

@Serializable
data class ResumeSummary(val id: String, val fileName: String, val textLength: Int, val createdAt: String, val jobRole: String? = null)

@Serializable
data class ResumeDetail(
    val id: String,
    val fileName: String,
    val textLength: Int,
    val createdAt: String,
    val text: String,
    /** 이 이력서로 지원하는 직무. 면접을 만들 때 jobRole을 생략하면 이 값을 쓴다. */
    val jobRole: String? = null,
)

interface ResumeStore {
    /** 사용자당 [maxPerUser]개를 넘으면 null을 돌려준다. */
    suspend fun create(userId: String, fileName: String, text: String, maxPerUser: Int, jobRole: String? = null): ResumeSummary?

    suspend fun list(userId: String): List<ResumeSummary>

    /** 다른 사용자의 이력서는 존재하지 않는 것으로 취급한다. */
    suspend fun find(userId: String, id: String): ResumeDetail?

    suspend fun delete(userId: String, id: String): Boolean

    /** null은 직무를 지운다. 없거나 남의 것이면 null. */
    suspend fun updateJobRole(userId: String, id: String, jobRole: String?): ResumeSummary?
}
