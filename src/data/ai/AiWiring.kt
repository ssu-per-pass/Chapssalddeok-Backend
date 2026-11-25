package moe.misakachan.chapssalddeok.data.ai

import io.ktor.client.HttpClient
import moe.misakachan.chapssalddeok.config.AiConfig
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.BudgetedQuotaGuard
import moe.misakachan.chapssalddeok.domain.ai.LlmProvider
import moe.misakachan.chapssalddeok.domain.ai.QuotaUnit
import moe.misakachan.chapssalddeok.domain.ai.SttProvider
import moe.misakachan.chapssalddeok.domain.ai.UsageLedger
import moe.misakachan.chapssalddeok.domain.interview.QuestionBankStore
import moe.misakachan.chapssalddeok.domain.interview.QuestionGenerator

class AiBundle(
    val router: AiRouter,
    val generator: QuestionGenerator,
    val llmRoutes: Map<AiTask, List<LlmProvider>>,
    val stt: SttProvider?,
)

/**
 * 설정된 키에 맞춰 공급자와 작업별 순서를 구성한다. 키가 하나도 없으면 null.
 *
 * - 꼬리질문(지연 중요): Groq 20b → Groq 120b → EXAONE
 * - 기본 질문 생성·평가(긴 문맥): Groq 120b → EXAONE(실서버에서 EXAONE은 응답이 60초를 넘겨 실패하는 일이 있어 폴백으로 둠)
 * - STT: Groq Whisper
 * 공급자 이름은 한도 기록의 키이기도 하다(`groq`, `groq-120b`, `groq-stt`, `exaone`).
 */
fun buildAi(config: AiConfig, client: HttpClient, ledger: UsageLedger, bank: QuestionBankStore): AiBundle? {
    if (!config.hasGroq && !config.hasExaone) return null

    // Groq 무료 한도: LLM 분당 30회, Whisper 분당 20회. EXAONE은 초당 1회 보고가 있어 한 줄로 세운다.
    val groq = if (config.hasGroq) {
        OpenAiCompatibleLlm("groq", client, config.groqBaseUrl, config.groqApiKey!!, config.groqModel, ProviderRateLimiter(2000, 2))
    } else null
    val groqLarge = if (config.hasGroq) {
        OpenAiCompatibleLlm("groq-120b", client, config.groqBaseUrl, config.groqApiKey!!, config.groqLargeModel, ProviderRateLimiter(2000, 2))
    } else null
    val exaone = if (config.hasExaone) {
        OpenAiCompatibleLlm("exaone", client, config.exaoneBaseUrl, config.exaoneApiKey!!, config.exaoneModel, ProviderRateLimiter(1000, 1))
    } else null
    val stt = if (config.hasGroq) {
        GroqWhisperStt(client, config.groqBaseUrl, config.groqApiKey!!, config.sttModel, ProviderRateLimiter(3000, 1))
    } else null

    val routes = mapOf(
        AiTask.FOLLOW_UP to listOfNotNull(groq, groqLarge, exaone),
        AiTask.QUESTION_GEN to listOfNotNull(groqLarge, exaone, groq),
        AiTask.EVALUATION to listOfNotNull(groqLarge, exaone),
    )
    val budgets = buildMap {
        put("groq" to QuotaUnit.TOKENS, config.groqDailyTokens)
        put("groq-120b" to QuotaUnit.TOKENS, config.groqDailyTokens)
        put("groq-stt" to QuotaUnit.AUDIO_SECONDS, config.groqDailyAudioSeconds)
    }
    val quota = BudgetedQuotaGuard(ledger, budgets, config.demoReserve, config.demoMode)
    val router = AiRouter(routes, stt, quota)
    return AiBundle(router, QuestionGenerator(router, bank), routes, stt)
}
