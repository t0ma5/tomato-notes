package tomato.notes

import com.simplemobiletools.commons.helpers.PROTECTION_FINGERPRINT
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import com.simplemobiletools.commons.helpers.PROTECTION_PIN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tomato.notes.extensions.notesDB
import tomato.notes.helpers.NoteSearchHelper
import tomato.notes.helpers.buildNotePreviews
import tomato.notes.helpers.previewText
import tomato.notes.models.NoteFileTooLargeException
import tomato.notes.models.NoteType
import tomato.notes.models.readNoteText

class LocksAndSavingTest : NotesTest() {

    @Test
    fun lockedNoteShowsNoText() = inBackground {
        val locked = context.notesDB.insertOrUpdate(note("Diary", "private words", protectionType = PROTECTION_PIN, protectionHash = "hash"))
        val open = context.notesDB.insertOrUpdate(note("Open", "public words"))

        val previews = buildNotePreviews(context, context.notesDB.getNotes())

        assertNull(previews[locked])
        assertEquals(listOf("public words"), previews[open])
        assertNull(context.notesDB.getNoteWithId(locked)!!.previewText(context))
    }

    @Test
    fun tileShowsTheFirstSixLinesWithText() = inBackground {
        val id = context.notesDB.insertOrUpdate(note("Long", "1\n\n2\n3\n4\n5\n6\n7"))

        assertEquals(listOf("1", "2", "3", "4", "5", "6"), buildNotePreviews(context, context.notesDB.getNotes())[id])
    }

    @Test
    fun searchFindsALockedNoteByTitleOnly() = inBackground {
        context.notesDB.insertOrUpdate(note("Diary", "private words", protectionType = PROTECTION_FINGERPRINT))
        context.notesDB.insertOrUpdate(note("Open", "public words"))
        val search = NoteSearchHelper(context)

        assertEquals(listOf("Open"), search.search("words").map { it.title })
        assertEquals(emptyList<String>(), search.search("private").map { it.title })
        assertEquals(listOf("Diary"), search.search("diary").map { it.title })
    }

    @Test
    fun searchReadsChecklistTitlesNotTheirStorageFormat() = inBackground {
        val items = """[{"id":1,"dateCreated":10,"title":"Oat milk","isDone":false}]"""
        context.notesDB.insertOrUpdate(note("List", items, NoteType.TYPE_CHECKLIST))
        val search = NoteSearchHelper(context)

        assertEquals(1, search.search("MILK").size)
        assertEquals(0, search.search("dateCreated").size)
    }

    @Test
    fun lockingAndUnlockingKeepTheText() = inBackground {
        val id = context.notesDB.insertOrUpdate(note("Note", "text"))

        context.notesDB.updateProtection(id, PROTECTION_PIN, "hash")
        val locked = context.notesDB.getNoteWithId(id)!!
        assertTrue(locked.isLocked())
        assertEquals("text", locked.value)

        context.notesDB.updateProtection(id, PROTECTION_NONE, "")
        assertEquals(note("Note", "text").copy(id = id), context.notesDB.getNoteWithId(id))
    }

    @Test
    fun savingTextKeepsTheLock() = inBackground {
        val id = context.notesDB.insertOrUpdate(note("Note", "old", protectionType = PROTECTION_PIN, protectionHash = "hash"))

        assertEquals(1, context.notesDB.updateValue(id, "new"))

        val saved = context.notesDB.getNoteWithId(id)!!
        assertEquals("new", saved.value)
        assertEquals(PROTECTION_PIN, saved.protectionType)
        assertEquals("hash", saved.protectionHash)
    }

    // A last save can arrive after the delete, it must not change the note in the bin
    @Test
    fun lateSaveDoesNotTouchADeletedNote() = inBackground {
        val id = context.notesDB.insertOrUpdate(note("Note", "kept"))
        context.notesDB.updateDeletedTs(id, 1000L)

        assertEquals(0, context.notesDB.updateValue(id, "too late"))
        assertEquals(0, context.notesDB.getNoteCount())

        context.notesDB.restoreNote(id)
        assertEquals("kept", context.notesDB.getNotes().single().value)
    }

    @Test
    fun emptyingOldItemsLeavesNewerOnes() = inBackground {
        val old = context.notesDB.insertOrUpdate(note("Old"))
        val recent = context.notesDB.insertOrUpdate(note("Recent"))
        val live = context.notesDB.insertOrUpdate(note("Live"))
        context.notesDB.updateDeletedTs(old, 1000L)
        context.notesDB.updateDeletedTs(recent, 5000L)

        context.notesDB.permanentlyDeleteNotesOlderThan(3000L)

        assertNull(context.notesDB.getNoteWithId(old))
        assertEquals("Recent", context.notesDB.getDeletedNotes().single().title)
        assertEquals(live, context.notesDB.getNotes().single().id)
    }

    @Test
    fun filesOverTheLimitAreRefused() {
        assertEquals("h\u00e9", "h\u00e9".toByteArray().inputStream().readNoteText(3))
        assertThrows(NoteFileTooLargeException::class.java) { "h\u00e9!".toByteArray().inputStream().readNoteText(3) }
    }
}
