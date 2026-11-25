package moe.misakachan.chapssalddeok

import moe.misakachan.chapssalddeok.domain.report.NonVerbalMetrics
import moe.misakachan.chapssalddeok.domain.report.ReportScoring
import moe.misakachan.chapssalddeok.domain.report.SpeechMetrics
import moe.misakachan.chapssalddeok.domain.report.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportScoringTest {
    private fun speech(rate: Double? = 300.0, fillersPerMin: Double? = 1.0, fillers: Int = 1, repeats: Int = 0, informal: Int = 0) =
        SpeechMetrics(3, 900, 180.0, rate, fillers, fillersPerMin, repeats, informal)

    @Test
    fun `clean delivery scores full marks`() {
        assertEquals(100, ReportScoring.speechScore(speech()))
    }

    @Test
    fun `speed outside the comfortable range and verbal habits cost points`() {
        assertEquals(85, ReportScoring.speechScore(speech(rate = 200.0)), "50 below the range, 0.3 points each")
        assertEquals(70, ReportScoring.speechScore(speech(fillersPerMin = 8.0)), "6 over the allowance, 5 points each, capped at 30")
        assertEquals(0, ReportScoring.speechScore(speech(rate = 50.0, fillersPerMin = 20.0, repeats = 9, informal = 9)))
    }

    @Test
    fun `falls back to counts when there is no duration`() {
        assertEquals(100, ReportScoring.speechScore(speech(rate = null, fillersPerMin = null, fillers = 3)))
        assertEquals(91, ReportScoring.speechScore(speech(rate = null, fillersPerMin = null, fillers = 6)))
    }

    @Test
    fun `non verbal score averages what the device reported`() {
        assertNull(ReportScoring.nonVerbalScore(NonVerbalMetrics(null, null)))
        assertEquals(80, ReportScoring.nonVerbalScore(NonVerbalMetrics(0.9, 0.7)))
        assertEquals(70, ReportScoring.nonVerbalScore(NonVerbalMetrics(null, 0.7)))
    }

    @Test
    fun `verdict follows the weighted overall score`() {
        val good = ReportScoring.score(speech(), NonVerbalMetrics(0.8, 0.8), content = 80)
        assertEquals(Verdict.PASS, good.verdict)
        assertEquals(85, good.overall, "0.6*80 + 0.25*100 + 0.15*80")
        val weak = ReportScoring.score(speech(), NonVerbalMetrics(0.8, 0.8), content = 30)
        assertEquals(Verdict.FAIL, weak.verdict)
        assertEquals(55, weak.overall)
        assertEquals("찹쌀떡", Verdict.label(good.verdict))
        assertEquals("미역국", Verdict.label(weak.verdict))
    }

    @Test
    fun `missing parts are left out and the weights renormalised`() {
        val noContent = ReportScoring.score(speech(), NonVerbalMetrics(null, null), content = null)
        assertEquals(100, noContent.overall)
        assertNull(noContent.content)
        assertNull(noContent.nonVerbal)
        assertTrue(ReportScoring.score(speech(informal = 9, fillersPerMin = 20.0), NonVerbalMetrics(null, null), null).overall < ReportScoring.PASS_THRESHOLD)
    }
}
