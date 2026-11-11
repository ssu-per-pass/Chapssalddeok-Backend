package moe.misakachan.chapssalddeok.transport

import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException.Reason

private const val MULTIPART_OVERHEAD = 64 * 1024L

private class Upload(val fileName: String, val bytes: ByteArray)

/** 업로드 크기 제한을 넘으면 null. 파일 파트가 없어도 null이 아닌 빈 결과(여기서는 예외)로 구분한다. */
private class UploadTooLarge : RuntimeException()

private suspend fun ApplicationCall.readPdfUpload(maxBytes: Long): Upload? {
    var upload: Upload? = null
    receiveMultipart().forEachPart { part ->
        if (part is PartData.FileItem && part.name == "file" && upload == null) {
            val bytes = part.provider().readRemaining(maxBytes + 1).readByteArray()
            if (bytes.size > maxBytes) throw UploadTooLarge()
            upload = Upload(sanitizeFileName(part.originalFileName), bytes)
        }
    }
    return upload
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
            val saved = services.resumes.create(user.id, upload.fileName, text, services.maxResumesPerUser)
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
        delete("/{id}") {
            val user = call.currentUser(services.users)
            if (services.resumes.delete(user.id, call.parameters["id"].orEmpty())) call.respond(HttpStatusCode.NoContent)
            else call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Resume not found"))
        }
    }
}
