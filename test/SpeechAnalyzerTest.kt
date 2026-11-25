package moe.misakachan.chapssalddeok

import moe.misakachan.chapssalddeok.domain.report.AnswerSample
import moe.misakachan.chapssalddeok.domain.report.SpeechAnalyzer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SpeechAnalyzerTest {
    private fun analyze(text: String, ms: Int? = 60_000) = SpeechAnalyzer.analyze(listOf(AnswerSample(text, ms)))

    @Test
    fun `computes syllables per minute from duration`() {
        val metrics = analyze("저는 개발자입니다.", ms = 6_000)
        assertEquals(8, metrics.syllables)
        assertEquals(80.0, assertNotNull(metrics.speechRateSpm), 0.001)
    }

    @Test
    fun `short or unknown durations give no per minute figures`() {
        assertNull(analyze("안녕하세요 저는 개발자입니다.", ms = 2_000).speechRateSpm)
        assertNull(analyze("안녕하세요 저는 개발자입니다.", ms = null).fillerPerMinute)
    }

    @Test
    fun `counts hesitation fillers but not demonstratives`() {
        val metrics = analyze("음... 저는 그, 프로젝트에서 어 서버를 만들었습니다. 그 프로젝트는 재미있었습니다.")
        assertEquals(3, metrics.fillerCount, "음, 그, 어 are fillers; 그 프로젝트 is a demonstrative")
    }

    @Test
    fun `counts repeated words and phrases`() {
        assertEquals(1, analyze("제가 제가 담당했습니다.").repetitionCount)
        assertEquals(1, analyze("서버를 만들고 서버를 만들고 배포했습니다.").repetitionCount)
        assertEquals(0, analyze("음 음 저는 개발자입니다.").repetitionCount, "repeated fillers count as fillers, not repetition")
    }

    @Test
    fun `flags casual endings and slang but accepts polite speech`() {
        assertEquals(0, analyze("저는 개발자입니다. 열심히 하겠습니다. 감사해요.").informalCount)
        assertEquals(3, analyze("그건 내가 했어. 진짜 재밌었다.").informalCount, "했어, 재밌었다 and 진짜")
        assertEquals(1, analyze("완전 어려웠어요.").informalCount, "slang counts even with a polite ending")
    }
}
