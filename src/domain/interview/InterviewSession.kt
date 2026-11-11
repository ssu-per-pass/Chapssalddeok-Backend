package moe.misakachan.chapssalddeok.domain.interview

import kotlinx.serialization.Serializable

@Serializable
data class InterviewSession(val id: String, val status: String = "created")

interface InterviewSessionStore {
    suspend fun create(userId: String): InterviewSession

    /** 다른 사용자의 세션은 존재하지 않는 것으로 취급한다. */
    suspend fun find(userId: String, id: String): InterviewSession?
}
