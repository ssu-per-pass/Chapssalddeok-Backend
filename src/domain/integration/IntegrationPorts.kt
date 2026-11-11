package moe.misakachan.chapssalddeok.domain.integration

/** 이력서 PDF에서 텍스트를 뽑는다. 거절 사유는 [PdfRejectedException]으로 알린다. */
interface PdfTextExtractor {
    suspend fun extract(pdf: ByteArray): String
}

class PdfRejectedException(val reason: Reason, message: String) : RuntimeException(message) {
    enum class Reason { NOT_A_PDF, TOO_MANY_PAGES, NO_TEXT, UNREADABLE }
}

/** 구현과 데이터 처리 정책은 요구사항이 정해질 때까지 미룬다. */
interface InterviewAiGateway {
    suspend fun generateReply(prompt: String): String
}
