package moe.misakachan.chapssalddeok

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import moe.misakachan.chapssalddeok.config.AiConfig
import moe.misakachan.chapssalddeok.config.AppEnv
import moe.misakachan.chapssalddeok.data.ai.buildAi
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.InMemoryUsageLedger
import moe.misakachan.chapssalddeok.domain.interview.QuestionBankStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {
    @Test
    fun `parses env files with comments quotes and export`() {
        val parsed = AppEnv.parse(
            listOf("# comment", "", "GROQ_API_KEY=gsk_abc", "export EXAONE_API_KEY=\"ex key\"", "  FIREBASE_PROJECT_ID = demo ", "broken line", "EMPTY="),
        )
        assertEquals("gsk_abc", parsed["GROQ_API_KEY"])
        assertEquals("ex key", parsed["EXAONE_API_KEY"])
        assertEquals("demo", parsed["FIREBASE_PROJECT_ID"])
        assertEquals("", parsed["EMPTY"])
        assertFalse("broken line" in parsed)
    }

    @Test
    fun `real environment wins over the env file and a missing file is fine`() {
        val file = Files.createTempFile("cs-env", ".env")
        try {
            Files.writeString(file, "A=from-file\nB=only-file\n")
            val loaded = AppEnv.load(mapOf("APP_ENV_FILE" to file.toString(), "A" to "from-env"))
            assertEquals("from-env", loaded["A"])
            assertEquals("only-file", loaded["B"])
        } finally {
            Files.deleteIfExists(file)
        }
        assertEquals(mapOf("APP_ENV_FILE" to "/no/such/file"), AppEnv.load(mapOf("APP_ENV_FILE" to "/no/such/file")))
    }

    @Test
    fun `reads ai settings with defaults and overrides`() {
        val defaults = AiConfig.fromEnv(emptyMap())
        assertFalse(defaults.hasGroq)
        assertFalse(defaults.hasExaone)
        assertEquals(200_000L, defaults.groqDailyTokens)
        val custom = AiConfig.fromEnv(
            mapOf("GROQ_API_KEY" to " k ", "EXAONE_API_KEY" to "e", "EXAONE_ENABLED" to "FALSE", "AI_DEMO_RESERVE" to "5", "AI_DEMO_MODE" to "true", "GROQ_DAILY_TOKENS" to "1000"),
        )
        assertTrue(custom.hasGroq)
        assertFalse(custom.hasExaone, "EXAONE_ENABLED=false must keep EXAONE off even with a key")
        assertEquals("k", custom.groqApiKey)
        assertEquals(0.9, custom.demoReserve)
        assertTrue(custom.demoMode)
        assertEquals(1000L, custom.groqDailyTokens)
    }

    private val bank = object : QuestionBankStore {
        override suspend fun find(resumeId: String, jobRole: String) = emptyList<String>()
        override suspend fun save(resumeId: String, jobRole: String, questions: List<String>) = Unit
    }

    private fun routes(config: AiConfig) =
        buildAi(config, HttpClient(MockEngine { respond("") }), InMemoryUsageLedger(), bank)

    @Test
    fun `routes follow the configured keys`() {
        assertNull(routes(AiConfig(null, null)))

        val both = assertNotNull(routes(AiConfig("g", "e")))
        assertEquals(listOf("groq", "groq-120b", "exaone"), both.llmRoutes[AiTask.FOLLOW_UP]!!.map { it.name })
        assertEquals(listOf("groq-120b", "exaone", "groq"), both.llmRoutes[AiTask.QUESTION_GEN]!!.map { it.name })
        assertEquals("groq-stt", both.stt?.name)

        val groqOnly = assertNotNull(routes(AiConfig("g", null)))
        assertEquals(listOf("groq-120b", "groq"), groqOnly.llmRoutes[AiTask.QUESTION_GEN]!!.map { it.name })

        val exaoneOnly = assertNotNull(routes(AiConfig(null, "e")))
        assertEquals(listOf("exaone"), exaoneOnly.llmRoutes[AiTask.FOLLOW_UP]!!.map { it.name })
        assertNull(exaoneOnly.stt)

        val exaoneOff = assertNotNull(routes(AiConfig("g", "e", exaoneEnabled = false)))
        assertTrue(exaoneOff.llmRoutes.values.flatten().none { it.name == "exaone" }, "no resume text may reach EXAONE when disabled")
    }
}
