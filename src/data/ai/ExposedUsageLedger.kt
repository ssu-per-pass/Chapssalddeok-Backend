package moe.misakachan.chapssalddeok.data.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.domain.ai.QuotaUnit
import moe.misakachan.chapssalddeok.domain.ai.UsageLedger
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.time.LocalDate

object AiUsage : Table("$APP_SCHEMA.ai_usage") {
    val day = date("usage_date")
    val provider = varchar("provider", 32)
    val unit = varchar("unit", 16)
    val amount = long("amount")
    override val primaryKey = PrimaryKey(day, provider, unit)
}

class ExposedUsageLedger(private val database: Database) : UsageLedger {
    override suspend fun total(day: LocalDate, provider: String, unit: QuotaUnit): Long = withContext(Dispatchers.IO) {
        transaction(database) { find(day, provider, unit) ?: 0L }
    }

    /** 단일 인스턴스에서 BudgetedQuotaGuard의 뮤텍스 안에서만 호출한다. */
    override suspend fun add(day: LocalDate, provider: String, unit: QuotaUnit, delta: Long) {
        withContext(Dispatchers.IO) {
            transaction(database) {
                val current = find(day, provider, unit)
                if (current == null) {
                    AiUsage.insert {
                        it[AiUsage.day] = day
                        it[AiUsage.provider] = provider
                        it[AiUsage.unit] = unit.name
                        it[amount] = delta
                    }
                } else {
                    AiUsage.update({ key(day, provider, unit) }) { it[amount] = current + delta }
                }
            }
        }
    }

    private fun key(day: LocalDate, provider: String, unit: QuotaUnit) =
        (AiUsage.day eq day) and (AiUsage.provider eq provider) and (AiUsage.unit eq unit.name)

    private fun find(day: LocalDate, provider: String, unit: QuotaUnit): Long? =
        AiUsage.selectAll().where { key(day, provider, unit) }.singleOrNull()?.get(AiUsage.amount)
}
