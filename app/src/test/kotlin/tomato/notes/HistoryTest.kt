package tomato.notes

import com.simplemobiletools.commons.helpers.SORT_BY_CUSTOM
import com.simplemobiletools.commons.helpers.SORT_BY_TITLE
import com.simplemobiletools.commons.helpers.SORT_DESCENDING
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import tomato.notes.helpers.Pbkdf2
import tomato.notes.models.ChecklistItem
import tomato.notes.models.SnapshotHistory
import tomato.notes.models.TextHistory
import tomato.notes.models.TextHistoryItem

// Plain code without Android: undo and redo, checklist order and the backup key
class HistoryTest {

    @Test
    fun checklistUndoAndRedo() {
        val history = SnapshotHistory()
        history.push("a")
        history.push("b")

        assertEquals("b", history.undo("c"))
        assertEquals("a", history.undo("b"))
        assertNull(history.undo("a"))
        assertEquals("b", history.redo("a"))
        assertEquals("c", history.redo("b"))
        assertNull(history.redo("c"))
    }

    @Test
    fun aNewChangeDropsTheRedoSteps() {
        val history = SnapshotHistory()
        history.push("a")
        history.undo("b")
        history.push("a")

        assertFalse(history.canRedo())
    }

    @Test
    fun textHistoryForgetsTheOldestStepsFirst() {
        val history = TextHistory()
        repeat(600) { history.add(TextHistoryItem(it, "", "x")) }

        assertEquals(500, history.history.size)
        assertEquals(500, history.position)
        assertEquals(599, history.getPrevious()!!.start)
        assertEquals(100, history.history.first().start)
    }

    @Test
    fun checklistOrder() {
        val items = listOf(ChecklistItem(1, 1, "b", true), ChecklistItem(2, 2, "c", false), ChecklistItem(3, 3, "a", false))
        fun order(sorting: Int, moveDone: Boolean) = ChecklistItem.displayOrder(items, sorting, moveDone).map { it.id }

        assertEquals(listOf(1, 2, 3), order(SORT_BY_CUSTOM, false))
        assertEquals(listOf(2, 3, 1), order(SORT_BY_CUSTOM, true))
        assertEquals(listOf(3, 1, 2), order(SORT_BY_TITLE, false))
        assertEquals(listOf(3, 2, 1), order(SORT_BY_TITLE, true))
        assertEquals(listOf(2, 1, 3), order(SORT_BY_TITLE or SORT_DESCENDING, false))
    }

    // Published PBKDF2-HMAC-SHA256 test values: if these change, older encrypted backups can't be opened any more
    @Test
    fun backupKeyMatchesTheStandard() {
        assertArrayEquals(
            hex("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"),
            Pbkdf2.deriveKey("password", "salt".toByteArray(), 1, 32)
        )
        assertArrayEquals(
            hex("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a"),
            Pbkdf2.deriveKey("password", "salt".toByteArray(), 4096, 32)
        )
    }

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
