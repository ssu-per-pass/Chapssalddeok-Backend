package moe.misakachan.chapssalddeok

import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.data.resume.PdfBoxTextExtractor
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException
import moe.misakachan.chapssalddeok.domain.integration.PdfRejectedException.Reason
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 테스트용 PDF 생성. 표준 폰트만 써서 영문 텍스트로 검증한다. */
fun samplePdf(pages: List<String?>): ByteArray {
    val out = ByteArrayOutputStream()
    PDDocument().use { doc ->
        pages.forEach { text ->
            val page = PDPage()
            doc.addPage(page)
            if (text != null) {
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText(text)
                    cs.endText()
                }
            }
        }
        doc.save(out)
    }
    return out.toByteArray()
}

class PdfBoxTextExtractorTest {
    private val extractor = PdfBoxTextExtractor(maxPages = 3, maxChars = 50)

    private fun reasonOf(bytes: ByteArray): Reason =
        assertFailsWith<PdfRejectedException> { runBlocking { extractor.extract(bytes) } }.reason

    @Test
    fun `extracts text from every page`() {
        val text = runBlocking { extractor.extract(samplePdf(listOf("Kotlin Android", "Ktor server"))) }
        assertTrue("Kotlin Android" in text && "Ktor server" in text, text)
    }

    @Test
    fun `truncates to the configured length`() {
        val text = runBlocking { extractor.extract(samplePdf(listOf("x".repeat(200)))) }
        assertEquals(50, text.length)
    }

    @Test
    fun `rejects non-pdf bytes`() {
        assertEquals(Reason.NOT_A_PDF, reasonOf("hello".toByteArray()))
    }

    @Test
    fun `rejects broken pdf`() {
        assertEquals(Reason.UNREADABLE, reasonOf("%PDF-1.7\nbroken".toByteArray()))
    }

    @Test
    fun `rejects pdf without text such as scanned images`() {
        assertEquals(Reason.NO_TEXT, reasonOf(samplePdf(listOf(null))))
    }

    @Test
    fun `rejects pdf with too many pages`() {
        assertEquals(Reason.TOO_MANY_PAGES, reasonOf(samplePdf(List(4) { "page" })))
    }
}
