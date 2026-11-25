package moe.misakachan.chapssalddeok.domain.phone

import kotlinx.serialization.Serializable
import java.time.Instant

object PhoneScheduleStatus {
    /** 예약됨. 아직 면접이 시작되지 않았다. */
    const val SCHEDULED = "scheduled"

    /** 예약 시각에 앱이 전화 면접을 시작했다. */
    const val STARTED = "started"
}

@Serializable
data class PhoneSchedule(
    val id: String,
    val resumeId: String? = null,
    val jobRole: String? = null,
    /** ISO-8601 UTC 시각. */
    val scheduledAt: String,
    val status: String,
    /** 시작된 면접 세션. 시작 전에는 null. */
    val sessionId: String? = null,
)

interface PhoneScheduleStore {
    suspend fun create(userId: String, resumeId: String, jobRole: String?, scheduledAt: Instant): PhoneSchedule

    /** 예약 시각 순. [status]가 null이면 전부. */
    suspend fun list(userId: String, status: String? = null): List<PhoneSchedule>

    /** 다른 사용자의 예약은 존재하지 않는 것으로 취급한다. */
    suspend fun find(userId: String, id: String): PhoneSchedule?

    suspend fun delete(userId: String, id: String): Boolean

    suspend fun countScheduled(userId: String): Int

    /** `scheduled` 상태일 때만 `started`로 바꾸고 세션을 연결한다. 이미 시작됐으면 false. */
    suspend fun markStarted(id: String, sessionId: String): Boolean
}
