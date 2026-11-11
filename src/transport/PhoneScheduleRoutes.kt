package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

@Serializable
data class CreatePhoneScheduleRequest(val resumeId: String, val jobRole: String? = null, val scheduledAt: String)

/** 한 사용자가 동시에 가질 수 있는 예약 수. */
const val MAX_SCHEDULED_PER_USER = 10

/** 너무 먼 미래의 예약은 받지 않는다. */
private val MAX_LEAD = Duration.ofDays(30)

/** 알람이 울리기 전에 저장·동기화할 시간을 남기기 위한 최소 여유. */
private val MIN_LEAD = Duration.ofMinutes(1)

/** `/api/v1/phone-schedules` 아래의 경로. */
internal fun Route.phoneScheduleRoutes(services: ApiServices) {
    post {
        val user = call.currentUser(services.users)
        val request = call.receive<CreatePhoneScheduleRequest>()
        val at = try {
            OffsetDateTime.parse(request.scheduledAt).toInstant()
        } catch (e: DateTimeParseException) {
            return@post call.respond(HttpStatusCode.BadRequest, ApiError("invalid_schedule_time", "scheduledAt must be an ISO-8601 date-time with an offset"))
        }
        val now = services.clock.instant()
        if (at.isBefore(now.plus(MIN_LEAD)) || at.isAfter(now.plus(MAX_LEAD))) {
            return@post call.respond(HttpStatusCode.BadRequest, ApiError("invalid_schedule_time", "scheduledAt must be between 1 minute and 30 days from now"))
        }
        if ((request.jobRole?.length ?: 0) > 100) {
            return@post call.respond(HttpStatusCode.BadRequest, ApiError("invalid_job_role", "jobRole must be at most 100 characters"))
        }
        val resume = services.resumes.find(user.id, request.resumeId)
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
        if (services.phoneSchedules.countScheduled(user.id) >= MAX_SCHEDULED_PER_USER) {
            return@post call.respond(HttpStatusCode.Conflict, ApiError("schedule_limit_reached", "At most $MAX_SCHEDULED_PER_USER schedules can be pending"))
        }
        call.respond(HttpStatusCode.Created, services.phoneSchedules.create(user.id, resume.id, request.jobRole?.trim()?.takeIf { it.isNotEmpty() }, at))
    }
    get {
        val user = call.currentUser(services.users)
        call.respond(services.phoneSchedules.list(user.id, call.request.queryParameters["status"]))
    }
    delete("/{id}") {
        val user = call.currentUser(services.users)
        if (services.phoneSchedules.delete(user.id, call.parameters["id"].orEmpty())) call.respond(HttpStatusCode.NoContent)
        else call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Schedule not found"))
    }
}
