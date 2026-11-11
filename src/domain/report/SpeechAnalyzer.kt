package moe.misakachan.chapssalddeok.domain.report

data class AnswerSample(val transcript: String, val durationMs: Int?)

data class SpeechMetrics(
    val answerCount: Int,
    val syllables: Int,
    val speakingSeconds: Double,
    /** 분당 음절 수. 발화 시간이 너무 짧아 신뢰할 수 없으면 null. */
    val speechRateSpm: Double?,
    val fillerCount: Int,
    val fillerPerMinute: Double?,
    val repetitionCount: Int,
    val informalCount: Int,
)

/**
 * 답변 전사문에서 말버릇 지표를 계산하는 규칙 기반 분석기.
 * 형태소 분석기 없이 어절 단위 규칙으로 근사하므로 판정은 보수적이다(애매하면 세지 않는다).
 */
object SpeechAnalyzer {
    /** 이 시간보다 짧은 발화는 분당 지표를 내지 않는다. */
    const val MIN_SECONDS_FOR_RATE = 5.0

    private val FILLERS = setOf("어", "어어", "음", "으음", "흠", "에", "아", "그러니까", "저기", "뭐랄까")

    /** 지시어일 수도 있어서 쉼표·말줄임표가 뒤따르거나 같은 말이 반복될 때만 말버릇으로 본다. */
    private val AMBIGUOUS_FILLERS = setOf("그", "저")

    private val INFORMAL_WORDS = setOf("진짜", "진짜로", "완전", "엄청", "되게", "대박", "걍", "암튼", "짱", "쩔어")
    private val FORMAL_ENDINGS = listOf("요", "니다", "니까", "죠")
    private val INFORMAL_ENDINGS = listOf("어", "야", "지", "해", "래", "걸", "거든", "잖아", "네", "군", "냐", "다")

    private val sentenceSplit = Regex("[.?!…。\\n]+")
    private val edgePunct = Regex("^[\\p{Punct}…·~ㅋㅎ]+|[\\p{Punct}…·~ㅋㅎ]+$")

    fun analyze(samples: List<AnswerSample>): SpeechMetrics {
        var syllables = 0
        var millis = 0L
        var fillers = 0
        var repetitions = 0
        var informal = 0
        for (sample in samples) {
            val text = sample.transcript
            syllables += text.count { it in '가'..'힣' || it.isLetterOrDigit() && it.code < 0x3000 }
            sample.durationMs?.let { millis += it.coerceAtLeast(0) }
            val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val words = tokens.map { normalize(it) }
            fillers += countFillers(tokens, words)
            repetitions += countRepetitions(words)
            informal += countInformal(text, words)
        }
        val seconds = millis / 1000.0
        val usable = seconds >= MIN_SECONDS_FOR_RATE
        return SpeechMetrics(
            answerCount = samples.size,
            syllables = syllables,
            speakingSeconds = seconds,
            speechRateSpm = if (usable) syllables / (seconds / 60.0) else null,
            fillerCount = fillers,
            fillerPerMinute = if (usable) fillers / (seconds / 60.0) else null,
            repetitionCount = repetitions,
            informalCount = informal,
        )
    }

    private fun normalize(token: String) = token.replace(edgePunct, "")

    private fun countFillers(raw: List<String>, words: List<String>): Int {
        var count = 0
        for (i in words.indices) {
            val word = words[i]
            when {
                word in FILLERS -> count++
                word in AMBIGUOUS_FILLERS -> {
                    val pausedAfter = raw[i].last() in ",…" || raw[i].endsWith("..")
                    val repeated = words.getOrNull(i + 1) == word
                    if (pausedAfter || repeated) count++
                }
            }
        }
        return count
    }

    /** 바로 이어진 같은 어절, 같은 두 어절 묶음을 센다(말버릇 간투사는 제외). */
    private fun countRepetitions(words: List<String>): Int {
        val content = words.filter { it.isNotEmpty() && it !in FILLERS && it !in AMBIGUOUS_FILLERS }
        var count = 0
        var i = 0
        while (i < content.size - 1) {
            if (i + 3 < content.size && content[i] == content[i + 2] && content[i + 1] == content[i + 3]) {
                count++
                i += 2
            } else if (content[i] == content[i + 1]) {
                count++
                i += 1
            } else {
                i++
            }
        }
        return count
    }

    private fun countInformal(text: String, words: List<String>): Int {
        var count = words.count { it in INFORMAL_WORDS }
        for (sentence in text.split(sentenceSplit)) {
            val last = sentence.trim().split(Regex("\\s+")).lastOrNull()?.let { normalize(it) } ?: continue
            if (last.length < 2 || FORMAL_ENDINGS.any { last.endsWith(it) }) continue
            if (INFORMAL_ENDINGS.any { last.endsWith(it) }) count++
        }
        return count
    }
}
