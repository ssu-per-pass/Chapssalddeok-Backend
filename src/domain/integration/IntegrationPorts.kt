package moe.misakachan.chapssalddeok.domain.integration

/** Implementations and data handling rules are intentionally deferred until requirements are agreed. */
interface PdfTextExtractor {
    suspend fun extract(pdf: ByteArray): String
}

interface InterviewAiGateway {
    suspend fun generateReply(prompt: String): String
}
