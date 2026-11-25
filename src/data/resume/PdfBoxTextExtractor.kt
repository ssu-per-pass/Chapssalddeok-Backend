package moe.misakachan.chapssalddeok.data.resume

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException.Reason
import moe.misakachan.chapssalddeok.domain.integration.PdfTextExtractor
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

/**
 * 이력서 PDF 텍스트 추출. 서버 CPU가 약하므로 동시에 하나만 처리하고, 페이지 수와 결과 길이를 제한한다.
 */
class PdfBoxTextExtractor(
    private val maxPages: Int = 20,
    private val maxChars: Int = 30_000,
) : PdfTextExtractor {
    private val gate = Semaphore(1)

    override suspend fun extract(pdf: ByteArray): String {
        if (!hasPdfHeader(pdf)) throw PdfRejectedException(Reason.NOT_A_PDF, "Not a PDF file")
        return gate.withPermit { withContext(Dispatchers.IO) { parse(pdf) } }
    }

    private fun parse(pdf: ByteArray): String {
        val text = try {
            Loader.loadPDF(pdf).use { doc ->
                if (doc.numberOfPages > maxPages) {
                    throw PdfRejectedException(Reason.TOO_MANY_PAGES, "PDF has more than $maxPages pages")
                }
                PDFTextStripper().getText(doc)
            }
        } catch (e: PdfRejectedException) {
            throw e
        } catch (e: Exception) {
            throw PdfRejectedException(Reason.UNREADABLE, "PDF could not be read").also { it.initCause(e) }
        }
        val cleaned = text.replace("\r\n", "\n").lines().joinToString("\n") { it.trimEnd() }.trim()
        if (cleaned.isEmpty()) throw PdfRejectedException(Reason.NO_TEXT, "PDF contains no extractable text")
        return cleaned.take(maxChars)
    }

    private fun hasPdfHeader(bytes: ByteArray): Boolean {
        // 사양상 헤더는 앞 1024바이트 안에 있으면 된다.
        val head = bytes.copyOfRange(0, minOf(bytes.size, 1024)).toString(Charsets.ISO_8859_1)
        return head.contains("%PDF-")
    }
}
