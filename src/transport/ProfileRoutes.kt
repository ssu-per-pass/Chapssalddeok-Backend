package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import kotlinx.serialization.Serializable
import moe.misakachan.chapssalddeok.domain.user.ProfileUpdate

/** 보낸 필드만 바꾼다. 빈 문자열은 값을 지운다. */
@Serializable
data class UpdateProfileRequest(
    val displayName: String? = null,
    val email: String? = null,
    val jobRole: String? = null,
    val careerLevel: String? = null,
    val jobStatus: String? = null,
)

private const val MAX_NAME = 100
private const val MAX_EMAIL = 320
private const val MAX_JOB_ROLE = 100
private const val MAX_SHORT = 50

/** 잘못된 필드 이름. 모두 맞으면 null. */
private fun UpdateProfileRequest.invalidField(): String? = when {
    (displayName?.length ?: 0) > MAX_NAME -> "displayName"
    email != null && email.isNotEmpty() && (email.length > MAX_EMAIL || !EMAIL.matches(email)) -> "email"
    (jobRole?.length ?: 0) > MAX_JOB_ROLE -> "jobRole"
    (careerLevel?.length ?: 0) > MAX_SHORT -> "careerLevel"
    (jobStatus?.length ?: 0) > MAX_SHORT -> "jobStatus"
    else -> null
}

private val EMAIL = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

/** `/api/v1/me`: 내 정보 조회와 프로필 수정. */
internal fun Route.profileRoutes(services: ApiServices) {
    get { call.respond(call.currentUser(services.users)) }
    patch {
        val user = call.currentUser(services.users)
        val request = call.receive<UpdateProfileRequest>().let {
            it.copy(
                displayName = it.displayName?.trim(), email = it.email?.trim(), jobRole = it.jobRole?.trim(),
                careerLevel = it.careerLevel?.trim(), jobStatus = it.jobStatus?.trim(),
            )
        }
        request.invalidField()?.let {
            return@patch call.respond(HttpStatusCode.BadRequest, ApiError("invalid_profile", "$it is too long or malformed"))
        }
        val updated = services.users.updateProfile(
            user.id,
            ProfileUpdate(request.displayName, request.email, request.jobRole, request.careerLevel, request.jobStatus),
        )
        call.respond(updated)
    }
}
