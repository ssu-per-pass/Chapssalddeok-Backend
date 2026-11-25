package moe.misakachan.chapssalddeok

import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.ai.ChatMessage
import moe.misakachan.chapssalddeok.domain.ai.LlmProvider
import moe.misakachan.chapssalddeok.domain.ai.LlmResult
import moe.misakachan.chapssalddeok.domain.ai.ProviderException
import moe.misakachan.chapssalddeok.domain.ai.QuotaGuard
import moe.misakachan.chapssalddeok.domain.ai.QuotaUnit
import moe.misakachan.chapssalddeok.domain.ai.SttProvider
import moe.misakachan.chapssalddeok.domain.ai.SttResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FakeLlm(
    override val name: String,
    private val reply: (List<ChatMessage>) -> String = { "ok-$name" },
    private val tokens: Int = 100,
    private val fail: Boolean = false,
) : LlmProvider {
    val calls = mutableListOf<List<ChatMessage>>()
    override suspend fun chat(messages: List<ChatMessage>, maxTokens: Int): LlmResult {
        calls += messages
        if (fail) throw ProviderException("boom")
        return LlmResult(reply(messages), tokens, name)
    }
}

class FakeStt(override val name: String = "stt", private val text: String = "안녕하세요", private val fail: Boolean = false) : SttProvider {
    override suspend fun transcribe(wav: ByteArray, hint: String?): SttResult {
        if (fail) throw ProviderException("stt down")
        return SttResult(text, name)
    }
}

/** 호출을 기록하고, [limits]에 있는 공급자는 해당 양까지만 허용한다. */
class RecordingQuota(private val limits: Map<String, Long> = emptyMap()) : QuotaGuard {
    val used = mutableMapOf<Pair<String, QuotaUnit>, Long>()
    override suspend fun tryConsume(provider: String, unit: QuotaUnit, amount: Long): Boolean {
        val now = used[provider to unit] ?: 0L
        val limit = limits[provider]
        if (limit != null && now + amount > limit) return false
        used[provider to unit] = now + amount
        return true
    }

    override suspend fun adjust(provider: String, unit: QuotaUnit, delta: Long) {
        used[provider to unit] = (used[provider to unit] ?: 0L) + delta
    }
}

class AiRouterTest {
    private val msgs = { _: String -> listOf(ChatMessage.user("hello")) }

    @Test
    fun `uses the first provider and records actual usage`() = runBlocking<Unit> {
        val a = FakeLlm("a", tokens = 40)
        val quota = RecordingQuota()
        val router = AiRouter(mapOf(AiTask.FOLLOW_UP to listOf(a, FakeLlm("b"))), null, quota)
        assertEquals("ok-a", router.chat(AiTask.FOLLOW_UP, 50, msgs).text)
        assertEquals(40L, quota.used["a" to QuotaUnit.TOKENS])
        assertEquals(null, quota.used["b" to QuotaUnit.TOKENS])
    }

    @Test
    fun `falls back when a provider fails and refunds its reservation`() = runBlocking<Unit> {
        val quota = RecordingQuota()
        val router = AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(FakeLlm("a", fail = true), FakeLlm("b"))), null, quota)
        assertEquals("ok-b", router.chat(AiTask.QUESTION_GEN, 50, msgs).text)
        assertEquals(0L, quota.used["a" to QuotaUnit.TOKENS])
    }

    @Test
    fun `skips a provider whose quota is exhausted`() = runBlocking<Unit> {
        val a = FakeLlm("a")
        val router = AiRouter(mapOf(AiTask.FOLLOW_UP to listOf(a, FakeLlm("b"))), null, RecordingQuota(mapOf("a" to 10L)))
        assertEquals("ok-b", router.chat(AiTask.FOLLOW_UP, 50, msgs).text)
        assertEquals(0, a.calls.size)
    }

    @Test
    fun `builds the prompt per provider`() = runBlocking<Unit> {
        val a = FakeLlm("short", fail = true)
        val b = FakeLlm("long")
        val router = AiRouter(mapOf(AiTask.QUESTION_GEN to listOf(a, b)), null, RecordingQuota())
        router.chat(AiTask.QUESTION_GEN, 10) { name -> listOf(ChatMessage.user(if (name == "long") "x".repeat(100) else "x")) }
        assertEquals(1, a.calls.single().single().content.length)
        assertEquals(100, b.calls.single().single().content.length)
    }

    @Test
    fun `throws unavailable when every provider fails or none is routed`() = runBlocking<Unit> {
        val router = AiRouter(mapOf(AiTask.FOLLOW_UP to listOf(FakeLlm("a", fail = true))), null, RecordingQuota())
        assertFailsWith<AiUnavailableException> { router.chat(AiTask.FOLLOW_UP, 10, msgs) }
        assertFailsWith<AiUnavailableException> { router.chat(AiTask.EVALUATION, 10, msgs) }
    }

    @Test
    fun `transcribe reserves audio seconds and refunds on failure`() = runBlocking<Unit> {
        val quota = RecordingQuota()
        assertEquals("안녕하세요", AiRouter(emptyMap(), FakeStt(), quota).transcribe(ByteArray(1), 12.2, null).text)
        assertEquals(13L, quota.used["stt" to QuotaUnit.AUDIO_SECONDS])
        val failQuota = RecordingQuota()
        assertFailsWith<AiUnavailableException> { AiRouter(emptyMap(), FakeStt(fail = true), failQuota).transcribe(ByteArray(1), 5.0, null) }
        assertEquals(0L, failQuota.used["stt" to QuotaUnit.AUDIO_SECONDS])
        assertFailsWith<AiUnavailableException> { AiRouter(emptyMap(), null, quota).transcribe(ByteArray(1), 1.0, null) }
    }
}
