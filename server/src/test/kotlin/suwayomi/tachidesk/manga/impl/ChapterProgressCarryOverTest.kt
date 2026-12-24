package suwayomi.tachidesk.manga.impl

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.util.source.StubSource
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterTable
import suwayomi.tachidesk.server.user.UserManager
import suwayomi.tachidesk.server.user.model.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.clearTables
import suwayomi.tachidesk.test.createLibraryManga

class ChapterProgressCarryOverTest : ApplicationTest() {
    @AfterEach
    fun tearDown() {
        clearTables(UserChapterTable, ChapterTable, MangaTable)
    }

    private fun chapter(url: String) =
        SChapter.create().apply {
            this.url = url
            name = "Chapter 1"
            chapter_number = 1f
        }

    @Test
    fun `an account keeps its progress when the source changes a chapter's address`() =
        runBlocking {
            val mangaId = createLibraryManga("moved")
            val reader = UserManager.createUser("reader-${System.nanoTime()}", "password-123")
            val manga = transaction { MangaTable.selectAll().where { MangaTable.id eq mangaId }.first() }

            Chapter.updateChapterListDatabase(manga, listOf(chapter("/old")), StubSource(1L))
            transaction {
                val oldId = ChapterTable.selectAll().where { ChapterTable.manga eq mangaId }.first()[ChapterTable.id]
                UserChapterTable.insert {
                    it[user] = EntityID(reader.id, UserTable)
                    it[chapter] = oldId
                    it[isRead] = true
                }
            }

            Chapter.updateChapterListDatabase(manga, listOf(chapter("/new")), StubSource(1L))

            val read =
                transaction {
                    (UserChapterTable innerJoin ChapterTable)
                        .selectAll()
                        .where { (ChapterTable.url eq "/new") and (UserChapterTable.user eq reader.id) }
                        .map { it[UserChapterTable.isRead] }
                }
            UserManager.deleteUser(reader.id)
            assertEquals(listOf(true), read)
        }
}
