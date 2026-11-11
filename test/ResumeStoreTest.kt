package moe.misakachan.chapssalddeok

import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.data.migration.Migrator
import moe.misakachan.chapssalddeok.data.resume.ExposedResumeStore
import moe.misakachan.chapssalddeok.data.user.ExposedUserStore
import org.h2.jdbcx.JdbcDataSource
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResumeStoreTest {
    private fun setup(): Pair<ExposedResumeStore, ExposedUserStore> {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:resume-${System.nanoTime()};MODE=PostgreSQL;DB_CLOSE_DELAY=-1") }
        Migrator(ds).migrate()
        val db = Database.connect(ds)
        return ExposedResumeStore(db) to ExposedUserStore(db)
    }

    @Test
    fun `stores lists reads and deletes a resume`() = runBlocking<Unit> {
        val (resumes, users) = setup()
        val alice = users.upsertByFirebaseUid("alice", null, null).id
        val created = assertNotNull(resumes.create(alice, "cv.pdf", "한글 이력서 text", 5))
        assertEquals("cv.pdf", created.fileName)
        assertEquals(11, created.textLength)
        assertEquals(listOf(created), resumes.list(alice))
        assertEquals("한글 이력서 text", resumes.find(alice, created.id)?.text)
        assertTrue(resumes.delete(alice, created.id))
        assertNull(resumes.find(alice, created.id))
        assertTrue(!resumes.delete(alice, created.id))
    }

    @Test
    fun `other users cannot see or delete a resume`() = runBlocking<Unit> {
        val (resumes, users) = setup()
        val alice = users.upsertByFirebaseUid("alice", null, null).id
        val bob = users.upsertByFirebaseUid("bob", null, null).id
        val created = assertNotNull(resumes.create(alice, "cv.pdf", "secret", 5))
        assertNull(resumes.find(bob, created.id))
        assertTrue(resumes.list(bob).isEmpty())
        assertTrue(!resumes.delete(bob, created.id))
        assertNotNull(resumes.find(alice, created.id))
    }

    @Test
    fun `enforces the per-user limit`() = runBlocking<Unit> {
        val (resumes, users) = setup()
        val alice = users.upsertByFirebaseUid("alice", null, null).id
        repeat(2) { assertNotNull(resumes.create(alice, "cv$it.pdf", "t", 2)) }
        assertNull(resumes.create(alice, "extra.pdf", "t", 2))
        val bob = users.upsertByFirebaseUid("bob", null, null).id
        assertNotNull(resumes.create(bob, "cv.pdf", "t", 2))
    }
}
