package moe.misakachan.chapssalddeok.data

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import moe.misakachan.chapssalddeok.data.migration.Migrator
import org.jetbrains.exposed.v1.jdbc.Database
import javax.sql.DataSource

data class DatabaseConfig(val jdbcUrl: String, val username: String, val password: String, val migrateOnStart: Boolean = true) {
    companion object {
        fun fromEnvironment(env: Map<String, String> = System.getenv()): DatabaseConfig? {
            val url = env["DATABASE_URL"] ?: return null
            require(url.startsWith("jdbc:postgresql:")) { "DATABASE_URL must be a PostgreSQL JDBC URL" }
            return DatabaseConfig(
                url,
                requireNotNull(env["DATABASE_USER"]),
                requireNotNull(env["DATABASE_PASSWORD"]),
                env["DATABASE_MIGRATE"] != "false",
            )
        }
    }
}

class DatabaseResources(private val config: DatabaseConfig) : AutoCloseable {
    private val pool = HikariDataSource(HikariConfig().apply {
        jdbcUrl = config.jdbcUrl
        username = config.username
        password = config.password
        // 무료 VM(RAM 1GB)에서 다른 서비스와 공존하므로 작게 유지한다.
        maximumPoolSize = 4
        initializationFailTimeout = -1
    })
    val dataSource: DataSource get() = pool
    val database: Database = Database.connect(pool)

    /** 시작 시 한 번 호출한다. 실패하면 예외를 던져 잘못된 스키마로 서비스하지 않는다. */
    fun migrateIfEnabled(): List<String> = if (config.migrateOnStart) Migrator(pool).migrate() else emptyList()

    override fun close() = pool.close()
}
