package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException.Reason

private const val MULTIPART_OVERHEAD = 64 * 1024L

private class Upload(val fileName: String, val bytes: ByteArray, val jobRole: String?)

@Serializable
data class UpdateResumeRequest(val jobRole: String? = null)

private const val MAX_JOB_ROLE = 100

private class InvalidJobRole : RuntimeException()

/** 앞뒤 공백을 지우고 빈 값은 null. 너무 길면 [InvalidJobRole]. */
private fun cleanJobRole(raw: String?): String? {
    val role = raw?.trim()?.ifEmpty { null } ?: return null
    if (role.length > MAX_JOB_ROLE) throw InvalidJobRole()
    return role
}

private val invalidJobRole = ApiError("invalid_job_role", "jobRole must be at most $MAX_JOB_ROLE characters")

/** 업로드 크기 제한을 넘으면 null. 파일 파트가 없어도 null이 아닌 빈 결과(여기서는 예외)로 구분한다. */
private class UploadTooLarge : RuntimeException()

private suspend fun ApplicationCall.readPdfUpload(maxBytes: Long): Upload? {
    var file: Pair<String, ByteArray>? = null
    var jobRole: String? = null
    receiveMultipart().forEachPart { part ->
        if (part is PartData.FileItem && part.name == "file" && file == null) {
            val bytes = part.provider().readRemaining(maxBytes + 1).readByteArray()
            if (bytes.size > maxBytes) throw UploadTooLarge()
            file = sanitizeFileName(part.originalFileName) to bytes
        } else if (part is PartData.FormItem && part.name == "jobRole") {
            jobRole = part.value
        }
    }
    return file?.let { (name, bytes) -> Upload(name, bytes, jobRole) }
}

private fun sanitizeFileName(raw: String?): String =
    raw.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim().take(255).ifEmpty { "resume.pdf" }

internal fun Route.resumeRoutes(services: ApiServices) {
    route("/resumes") {
        post {
            val user = call.currentUser(services.users)
            val tooLarge = ApiError("payload_too_large", "PDF must be at most ${services.maxUploadBytes / (1024 * 1024)} MB")
            val declared = call.request.contentLength()
            if (declared != null && declared > services.maxUploadBytes + MULTIPART_OVERHEAD) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, tooLarge)
            }
            val limitReached = ApiError("resume_limit_reached", "At most ${services.maxResumesPerUser} resumes can be stored")
            // PDF 파싱 전에 한도를 먼저 확인한다. 실제 한도는 저장 시점에 다시 원자적으로 검사한다.
            if (services.resumes.list(user.id).size >= services.maxResumesPerUser) {
                return@post call.respond(HttpStatusCode.Conflict, limitReached)
            }
            val upload = try {
                call.readPdfUpload(services.maxUploadBytes)
            } catch (e: UploadTooLarge) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, tooLarge)
            } ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("missing_file", "Multipart field 'file' is required"))
            val jobRole = try {
                cleanJobRole(upload.jobRole)
            } catch (e: InvalidJobRole) {
                return@post call.respond(HttpStatusCode.BadRequest, invalidJobRole)
            }

            val text = try {
                services.pdf.extract(upload.bytes)
            } catch (e: PdfRejectedException) {
                val (status, code) = when (e.reason) {
                    Reason.NOT_A_PDF, Reason.UNREADABLE -> HttpStatusCode.BadRequest to "invalid_pdf"
                    Reason.TOO_MANY_PAGES -> HttpStatusCode.UnprocessableEntity to "too_many_pages"
                    Reason.NO_TEXT -> HttpStatusCode.UnprocessableEntity to "no_text"
                }
                return@post call.respond(status, ApiError(code, e.message.orEmpty()))
            }
            val saved = services.resumes.create(user.id, upload.fileName, text, services.maxResumesPerUser, jobRole)
                ?: return@post call.respond(HttpStatusCode.Conflict, limitReached)
            call.respond(HttpStatusCode.Created, saved)
        }
        get { call.respond(services.resumes.list(call.currentUser(services.users).id)) }
        get("/{id}") {
            val user = call.currentUser(services.users)
            val resume = services.resumes.find(user.id, call.parameters["id"].orEmpty())
            if (resume == null) call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
            else call.respond(resume)
        }
        patch("/{id}") {
            val user = call.currentUser(services.users)
            val jobRole = try {
                cleanJobRole(call.receive<UpdateResumeRequest>().jobRole)
            } catch (e: InvalidJobRole) {
                return@patch call.respond(HttpStatusCode.BadRequest, invalidJobRole)
            }
            val updated = services.resumes.updateJobRole(user.id, call.parameters["id"].orEmpty(), jobRole)
            if (updated == null) call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
            else call.respond(updated)
        }
        delete("/{id}") {
            val user = call.currentUser(services.users)
            if (services.resumes.delete(user.id, call.parameters["id"].orEmpty())) call.respond(HttpStatusCode.NoContent)
            else call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
        }
    }
}
