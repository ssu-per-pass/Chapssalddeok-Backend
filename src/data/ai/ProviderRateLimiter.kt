package moe.misakachan.chapssalddeok.data.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * 공급자 호출의 시작 간격과 동시 실행 수를 제한한다. 서버가 한 대라서 프로세스 안에서 처리한다.
 * 예: EXAONE은 초당 1회 보고가 있어 minIntervalMs=1000, concurrency=1로 한 줄로 세운다.
 */
class ProviderRateLimiter(private val minIntervalMs: Long = 0, concurrency: Int = 1) {
    private val permits = Semaphore(concurrency)
    private val gate = Mutex()
    private var nextStartNanos = 0L

    suspend fun <T> run(block: suspend () -> T): T = permits.withPermit {
        if (minIntervalMs > 0) {
            gate.withLock {
                val waitMs = (nextStartNanos - System.nanoTime()) / 1_000_000
                if (waitMs > 0) delay(waitMs)
                nextStartNanos = System.nanoTime() + minIntervalMs * 1_000_000
            }
        }
        block()
    }
}
