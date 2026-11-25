package moe.misakachan.chapssalddeok

import moe.misakachan.chapssalddeok.data.migration.APP_SCHEMA
import moe.misakachan.chapssalddeok.data.migration.Migration
import moe.misakachan.chapssalddeok.data.migration.Migrator
import org.h2.jdbcx.JdbcDataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigratorTest {
    private fun ds(name: String) = JdbcDataSource().apply { setURL("jdbc:h2:mem:$name;MODE=PostgreSQL;DB_CLOSE_DELAY=-1") }

    private fun tables(ds: JdbcDataSource, schema: String): Set<String> = ds.connection.use { c ->
        c.metaData.getTables(null, schema.uppercase(), "%", arrayOf("TABLE")).use { rs ->
            buildSet { while (rs.next()) add(rs.getString("TABLE_NAME").lowercase()) }
        }
    }

    @Test
    fun `creates all tables only inside the app schema and is idempotent`() {
        val ds = ds("mig-1")
        assertEquals(listOf("V001", "V002", "V003", "V004", "V005"), Migrator(ds).migrate())
        assertEquals(emptyList(), Migrator(ds).migrate())
        val expected = setOf(
            "users", "resumes", "interview_sessions", "questions", "answers", "reports", "report_metrics", "schema_migrations",
            "ai_usage", "question_bank", "question_metrics", "phone_schedules",
        )
        assertEquals(expected, tables(ds, APP_SCHEMA))
        assertTrue(tables(ds, "public").isEmpty(), "nothing may be created in the public schema")
    }

    @Test
    fun `failed migration is not recorded as applied`() {
        // H2는 DDL이 자동 커밋되어 테이블 롤백은 검증할 수 없다(PostgreSQL은 DDL도 롤백된다). 기록 여부만 확인한다.
        val ds = ds("mig-2")
        val bad = Migration("V999", "CREATE TABLE $APP_SCHEMA.t1 (id INT); CREATE TABLE $APP_SCHEMA.t1 (id INT);")
        assertFailsWith<IllegalStateException> { Migrator(ds, listOf(bad)).migrate() }
        assertEquals(listOf("V999"), Migrator(ds, listOf(Migration("V999", "CREATE TABLE $APP_SCHEMA.t2 (id INT)"))).migrate())
    }
}
