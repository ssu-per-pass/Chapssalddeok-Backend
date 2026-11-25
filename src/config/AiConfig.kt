package moe.misakachan.chapssalddeok.config

/** AI 공급자 설정. 키는 서버 환경에서만 읽고 앱으로 내려보내지 않는다. */
data class AiConfig(
    val groqApiKey: String?,
    val exaoneApiKey: String?,
    /** false면 이력서 원문이 EXAONE으로 나가지 않는다(학습 이용 약관 때문에 필요할 때 끈다). */
    val exaoneEnabled: Boolean = true,
    val groqBaseUrl: String = "https://api.groq.com/openai/v1",
    val exaoneBaseUrl: String = "https://api.exaone.ai/v1",
    val groqModel: String = "openai/gpt-oss-20b",
    val groqLargeModel: String = "openai/gpt-oss-120b",
    val exaoneModel: String = "k-exaone_v2.5",
    val sttModel: String = "whisper-large-v3-turbo",
    val groqDailyTokens: Long = 200_000,
    val groqDailyAudioSeconds: Long = 28_800,
    /** 평소에 쓰지 않고 남겨 두는 비율. 데모 당일에는 [demoMode]로 해제한다. */
    val demoReserve: Double = 0.3,
    val demoMode: Boolean = false,
) {
    val hasGroq get() = !groqApiKey.isNullOrBlank()
    val hasExaone get() = exaoneEnabled && !exaoneApiKey.isNullOrBlank()

    companion object {
        fun fromEnv(env: Map<String, String>): AiConfig {
            val defaults = AiConfig(null, null)
            fun text(key: String, default: String) = env[key]?.takeIf { it.isNotBlank() } ?: default
            return AiConfig(
                groqApiKey = env["GROQ_API_KEY"]?.trim(),
                exaoneApiKey = env["EXAONE_API_KEY"]?.trim(),
                exaoneEnabled = env["EXAONE_ENABLED"]?.trim()?.lowercase() != "false",
                groqBaseUrl = text("GROQ_BASE_URL", defaults.groqBaseUrl),
                exaoneBaseUrl = text("EXAONE_BASE_URL", defaults.exaoneBaseUrl),
                groqModel = text("GROQ_MODEL", defaults.groqModel),
                groqLargeModel = text("GROQ_LARGE_MODEL", defaults.groqLargeModel),
                exaoneModel = text("EXAONE_MODEL", defaults.exaoneModel),
                sttModel = text("GROQ_STT_MODEL", defaults.sttModel),
                groqDailyTokens = env["GROQ_DAILY_TOKENS"]?.toLongOrNull() ?: defaults.groqDailyTokens,
                groqDailyAudioSeconds = env["GROQ_DAILY_AUDIO_SECONDS"]?.toLongOrNull() ?: defaults.groqDailyAudioSeconds,
                demoReserve = (env["AI_DEMO_RESERVE"]?.toDoubleOrNull() ?: defaults.demoReserve).coerceIn(0.0, 0.9),
                demoMode = env["AI_DEMO_MODE"]?.trim()?.lowercase() == "true",
            )
        }
    }
}
