package moe.misakachan.chapssalddeok.domain.user

import kotlinx.serialization.Serializable

@Serializable
data class User(
    val id: String,
    /** 처음엔 Firebase 토큰의 이메일. 이후 앱에서 바꾼 값이 우선한다. */
    val email: String? = null,
    val displayName: String? = null,
    /** 희망 직무. 면접 설정의 기본값으로 쓴다. */
    val jobRole: String? = null,
    /** 경력 구분(예: 신입, 경력 1~3년). */
    val careerLevel: String? = null,
    /** 구직 상태(예: 취업 준비 중). */
    val jobStatus: String? = null,
)

/** 프로필 수정. null은 그대로 두고, 빈 문자열은 값을 지운다. */
data class ProfileUpdate(
    val displayName: String? = null,
    val email: String? = null,
    val jobRole: String? = null,
    val careerLevel: String? = null,
    val jobStatus: String? = null,
)

interface UserStore {
    /** Firebase uid로 사용자를 찾고, 없으면 만든다. 이미 있으면 토큰의 이메일·이름으로 덮어쓰지 않는다. */
    suspend fun upsertByFirebaseUid(uid: String, email: String?, displayName: String?): User

    suspend fun updateProfile(id: String, update: ProfileUpdate): User
}
