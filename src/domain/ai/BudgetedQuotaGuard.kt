package moe.misakachan.chapssalddeok.domain.ai

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.LocalDate

interface UsageLedger {
    suspend fun total(day: LocalDate, provider: String, unit: QuotaUnit): Long
    suspend fun add(day: LocalDate, provider: String, unit: QuotaUnit, delta: Long)
}

class InMemoryUsageLedger : UsageLedger {
    private val data = mutableMapOf<Triple<LocalDate, String, QuotaUnit>, Long>()
    override suspend fun total(day: LocalDate, provider: String, unit: QuotaUnit) = data[Triple(day, provider, unit)] ?: 0L
    override suspend fun add(day: LocalDate, provider: String, unit: QuotaUnit, delta: Long) {
        val key = Triple(day, provider, unit)
        data[key] = (data[key] ?: 0L) + delta
    }
}

/**
 * UTC 날짜 기준 일 예산. 예산이 없는 항목은 제한하지 않고 기록만 한다.
 * 평소에는 예산의 [reserveFraction]만큼을 데모 당일용으로 남겨 두고, [demoMode]에서만 전부 쓴다.
 * 단일 인스턴스를 가정하고 프로세스 안의 뮤텍스로 예약을 직렬화한다.
 */
class BudgetedQuotaGuard(
    private val ledger: UsageLedger,
    private val budgets: Map<Pair<String, QuotaUnit>, Long>,
    private val reserveFraction: Double = 0.3,
    private val demoMode: Boolean = false,
    private val clock: Clock = Clock.systemUTC(),
) : QuotaGuard {
    private val mutex = Mutex()

    private fun today(): LocalDate = LocalDate.now(clock)

    override suspend fun tryConsume(provider: String, unit: QuotaUnit, amount: Long): Boolean = mutex.withLock {
        val day = today()
        val budget = budgets[provider to unit]
        if (budget != null) {
            val usable = if (demoMode) budget else (budget * (1.0 - reserveFraction)).toLong()
            if (ledger.total(day, provider, unit) + amount > usable) return@withLock false
        }
        ledger.add(day, provider, unit, amount)
        true
    }

    override suspend fun adjust(provider: String, unit: QuotaUnit, delta: Long) {
        if (delta == 0L) return
        mutex.withLock { ledger.add(today(), provider, unit, delta) }
    }
}
