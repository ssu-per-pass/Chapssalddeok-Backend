package moe.misakachan.chapssalddeok

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.data.ai.ExposedUsageLedger
import moe.misakachan.chapssalddeok.data.ai.ProviderRateLimiter
import moe.misakachan.chapssalddeok.domain.ai.BudgetedQuotaGuard
import moe.misakachan.chapssalddeok.domain.ai.InMemoryUsageLedger
import moe.misakachan.chapssalddeok.domain.ai.QuotaUnit
import org.jetbrains.exposed.v1.jdbc.Database
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuotaTest {
    private val budgets = mapOf(("groq" to QuotaUnit.TOKENS) to 1000L)

    @Test
    fun `keeps the demo reserve and releases it in demo mode`() = runBlocking<Unit> {
        val normal = BudgetedQuotaGuard(InMemoryUsageLedger(), budgets, reserveFraction = 0.3)
        assertTrue(normal.tryConsume("groq", QuotaUnit.TOKENS, 700))
        assertFalse(normal.tryConsume("groq", QuotaUnit.TOKENS, 1))
        val demo = BudgetedQuotaGuard(InMemoryUsageLedger(), budgets, reserveFraction = 0.3, demoMode = true)
        assertTrue(demo.tryConsume("groq", QuotaUnit.TOKENS, 1000))
        assertFalse(demo.tryConsume("groq", QuotaUnit.TOKENS, 1))
    }

    @Test
    fun `adjust refunds and unbudgeted units are not limited`() = runBlocking<Unit> {
        val guard = BudgetedQuotaGuard(InMemoryUsageLedger(), budgets, reserveFraction = 0.0)
        assertTrue(guard.tryConsume("groq", QuotaUnit.TOKENS, 1000))
        guard.adjust("groq", QuotaUnit.TOKENS, -400)
        assertTrue(guard.tryConsume("groq", QuotaUnit.TOKENS, 400))
        assertTrue(guard.tryConsume("exaone", QuotaUnit.TOKENS, 10_000_000))
    }

    @Test
    fun `usage resets on the next UTC day`() = runBlocking<Unit> {
        var now = Instant.parse("2026-12-01T23:59:00Z")
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant() = now
        }
        val guard = BudgetedQuotaGuard(InMemoryUsageLedger(), budgets, reserveFraction = 0.0, clock = clock)
        assertTrue(guard.tryConsume("groq", QuotaUnit.TOKENS, 1000))
        assertFalse(guard.tryConsume("groq", QuotaUnit.TOKENS, 1))
        now = Instant.parse("2026-12-02T00:00:01Z")
        assertTrue(guard.tryConsume("groq", QuotaUnit.TOKENS, 1000))
    }

    @Test
    fun `concurrent reservations never exceed the budget`() = runBlocking<Unit> {
        val guard = BudgetedQuotaGuard(InMemoryUsageLedger(), budgets, reserveFraction = 0.0)
        val granted = coroutineScope {
            (1..50).map { async(kotlinx.coroutines.Dispatchers.Default) { guard.tryConsume("groq", QuotaUnit.TOKENS, 100) } }.awaitAll()
        }.count { it }
        assertEquals(10, granted)
    }

    @Test
    fun `database ledger persists per day provider and unit`() = runBlocking<Unit> {
        val db = Database.connect(migratedDataSource())
        val ledger = ExposedUsageLedger(db)
        val day = LocalDate.of(2026, 12, 1)
        ledger.add(day, "groq", QuotaUnit.TOKENS, 100)
        ledger.add(day, "groq", QuotaUnit.TOKENS, 50)
        ledger.add(day, "groq", QuotaUnit.AUDIO_SECONDS, 7)
        assertEquals(150L, ledger.total(day, "groq", QuotaUnit.TOKENS))
        assertEquals(7L, ledger.total(day, "groq", QuotaUnit.AUDIO_SECONDS))
        assertEquals(0L, ledger.total(day.plusDays(1), "groq", QuotaUnit.TOKENS))
    }

    @Test
    fun `rate limiter spaces starts and caps concurrency`() = runBlocking<Unit> {
        val limiter = ProviderRateLimiter(minIntervalMs = 100, concurrency = 1)
        val running = AtomicInteger()
        var maxRunning = 0
        val starts = coroutineScope {
            (1..3).map {
                async(kotlinx.coroutines.Dispatchers.Default) {
                    limiter.run {
                        maxRunning = maxOf(maxRunning, running.incrementAndGet())
                        val t = System.nanoTime()
                        running.decrementAndGet()
                        t
                    }
                }
            }.awaitAll()
        }.sorted()
        assertEquals(1, maxRunning)
        assertTrue((starts[2] - starts[0]) / 1_000_000 >= 190, "starts must be spaced by the interval")
    }
}
