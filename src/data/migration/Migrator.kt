package moe.misakachan.chapssalddeok.data.migration

import javax.sql.DataSource

/** 모든 찹쌀떡 객체가 속하는 스키마. 같은 서버의 다른 서비스와 겹치지 않게 고정한다. */
const val APP_SCHEMA = "chapssalddeok"

data class Migration(val version: String, val sql: String)

object Migrations {
    private val files = listOf("V001__init.sql", "V002__ai_usage_question_bank.sql", "V003__report_details.sql", "V004__phone_schedules.sql",
        "V005__profile_and_interview_options.sql",
    )

    fun load(): List<Migration> = files.map { name ->
        val stream = Migrations::class.java.classLoader.getResourceAsStream("db/migration/$name")
            ?: error("Missing migration resource: $name")
        Migration(name.substringBefore("__"), stream.bufferedReader().use { it.readText() })
    }
}

/** 단일 인스턴스 기준의 단순 마이그레이션 실행기. 이력은 chapssalddeok.schema_migrations에만 기록한다. */
class Migrator(private val dataSource: DataSource, private val migrations: List<Migration> = Migrations.load()) {
    fun migrate(): List<String> = dataSource.connection.use { conn ->
        conn.autoCommit = false
        conn.createStatement().use {
            it.execute("CREATE SCHEMA IF NOT EXISTS $APP_SCHEMA")
            it.execute(
                "CREATE TABLE IF NOT EXISTS $APP_SCHEMA.schema_migrations (" +
                    "version VARCHAR(64) PRIMARY KEY, " +
                    "applied_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL)",
            )
        }
        conn.commit()
        val applied = conn.createStatement().use { st ->
            st.executeQuery("SELECT version FROM $APP_SCHEMA.schema_migrations").use { rs ->
                buildSet { while (rs.next()) add(rs.getString(1)) }
            }
        }
        val newlyApplied = mutableListOf<String>()
        for (m in migrations.filter { it.version !in applied }.sortedBy { it.version }) {
            try {
                conn.createStatement().use { st -> statements(m.sql).forEach { st.execute(it) } }
                conn.prepareStatement("INSERT INTO $APP_SCHEMA.schema_migrations (version) VALUES (?)").use {
                    it.setString(1, m.version)
                    it.executeUpdate()
                }
                conn.commit()
                newlyApplied += m.version
            } catch (e: Exception) {
                conn.rollback()
                throw IllegalStateException("Migration ${m.version} failed", e)
            }
        }
        newlyApplied
    }

    private fun statements(sql: String): List<String> =
        sql.lineSequence().filterNot { it.trimStart().startsWith("--") }.joinToString("\n")
            .split(";").map { it.trim() }.filter { it.isNotEmpty() }
}
