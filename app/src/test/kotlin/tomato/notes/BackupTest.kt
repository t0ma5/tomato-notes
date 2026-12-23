package tomato.notes

import com.google.gson.Gson
import com.simplemobiletools.commons.helpers.ExportResult
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import com.simplemobiletools.commons.helpers.PROTECTION_PIN
import com.simplemobiletools.commons.helpers.SORT_BY_TITLE
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import tomato.notes.activities.SettingsActivity
import tomato.notes.extensions.config
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.parseChecklistItems
import tomato.notes.helpers.NotesEncryptionHelper
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.BackupData
import tomato.notes.models.ChecklistItem
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class BackupTest : NotesTest() {
    // Only attached, not created: importing needs an activity as context, not its screen
    private val activity by lazy { Robolectric.buildActivity(SettingsActivity::class.java).get() }

    private fun export(password: String? = null): String {
        val output = ByteArrayOutputStream()
        val result = inBackground { NotesHelper(context).exportNotes(context.notesDB.getNotes(), output, password) }
        assertEquals(ExportResult.EXPORT_OK, result)
        return output.toString("UTF-8")
    }

    private fun importBackup(json: String): NotesHelper.ImportResult {
        val backup = Json.decodeFromString<BackupData>(json)
        var result: NotesHelper.ImportResult? = null
        val activity = activity
        inBackground {
            NotesHelper(activity).importNotes(activity, backup.notes, backup.checklistSorting, backup.checklistItemOrder) { result = it }
        }
        return result!!
    }

    private fun addNotes(vararg notes: Note) = inBackground { notes.map { context.notesDB.insertOrUpdate(it) } }

    private fun deleteAllNotes() = inBackground { context.notesDB.getNotes().forEach { context.notesDB.deleteNote(it) } }

    private fun allNotes() = inBackground { context.notesDB.getNotes() }

    @Test
    fun plainBackupComesBackComplete() {
        addNotes(
            note("Text", "Line 1\nLine \"2\" \\ \u00e9 \uD83C\uDF45").apply { pinned = 1; tags = "a,b"; isReadOnly = true; sortOrder = 1 },
            note("Counter", """[{"id":1,"dateCreated":5,"title":"Cups","count":3}]""", NoteType.TYPE_COUNTER).apply { sortOrder = 2 }
        )
        val before = allNotes().map { it.copy(id = null) }

        val json = export()
        deleteAllNotes()

        assertEquals(NotesHelper.ImportResult.IMPORT_OK, importBackup(json))
        assertEquals(before, allNotes().map { it.copy(id = null) })
    }

    @Test
    fun encryptedBackupNeedsItsPassword() {
        addNotes(note("Secret title", "Secret text"))

        val file = export("correct horse")

        assertTrue(NotesEncryptionHelper.isPasswordEncrypted(file))
        assertFalse(file.contains("Secret"))
        assertNull(NotesEncryptionHelper.decrypt(file, "wrong"))
        assertNull(NotesEncryptionHelper.decrypt(file, ""))

        val json = NotesEncryptionHelper.decrypt(file, "correct horse")!!
        deleteAllNotes()
        assertEquals(NotesHelper.ImportResult.IMPORT_OK, importBackup(json))
        assertEquals("Secret text", allNotes().single().value)
    }

    @Test
    fun damagedEncryptedBackupIsRejected() {
        val file = NotesEncryptionHelper.encrypt("some text", "password")
        val middle = file.length / 2
        val changed = if (file[middle] == 'A') 'B' else 'A'

        assertNull(NotesEncryptionHelper.decrypt(file.replaceRange(middle, middle + 1, changed.toString()), "password"))
        assertNull(NotesEncryptionHelper.decrypt(file.take(20), "password"))
        assertNull(NotesEncryptionHelper.decrypt("some text", "password"))
    }

    @Test
    fun sameTextEncryptsDifferentlyEachTime() {
        assertNotEquals(NotesEncryptionHelper.encrypt("text", "password"), NotesEncryptionHelper.encrypt("text", "password"))
    }

    // Another phone can't check the fingerprint or pattern, so a backup holds notes without their lock
    @Test
    fun backupLeavesLocksOutAndKeepsThemInTheApp() {
        addNotes(note("Locked", "text", protectionType = PROTECTION_PIN, protectionHash = "hash"))

        val exported = Json.decodeFromString<BackupData>(export()).notes.single()

        assertEquals(PROTECTION_NONE, exported.protectionType)
        assertEquals("", exported.protectionHash)
        assertEquals(PROTECTION_PIN, allNotes().single().protectionType)
        assertEquals("hash", allNotes().single().protectionHash)
    }

    @Test
    fun checklistIsExportedAsShownAndImportedAsStored() {
        val items = listOf(ChecklistItem(1, 10, "Pears", false), ChecklistItem(2, 20, "Apples", false), ChecklistItem(3, 30, "Milk", false))
        val id = addNotes(note("List", Gson().toJson(items), NoteType.TYPE_CHECKLIST)).single()
        context.config.saveChecklistSorting(id, SORT_BY_TITLE)

        val json = export()
        val exported = Json.decodeFromString<BackupData>(json).notes.single()
        assertEquals(listOf("Apples", "Milk", "Pears"), exported.value.parseChecklistItems()!!.map { it.title })

        deleteAllNotes()
        importBackup(json)
        val imported = allNotes().single()
        assertEquals(listOf("Pears", "Apples", "Milk"), imported.value.parseChecklistItems()!!.map { it.title })
        assertEquals(SORT_BY_TITLE, context.config.getChecklistSorting(imported.id))
    }

    @Test
    fun importingTwiceAddsNothing() {
        addNotes(note("One", "1"), note("Two", "2"))
        val json = export()

        assertEquals(NotesHelper.ImportResult.IMPORT_NOTHING_NEW, importBackup(json))
        assertEquals(2, allNotes().size)
    }

    @Test
    fun importNeverOverwritesANoteWithTheSameTitle() {
        val id = addNotes(note("Shopping", "old")).single()
        val json = export()
        inBackground { context.notesDB.updateValue(id, "new") }

        assertEquals(NotesHelper.ImportResult.IMPORT_OK, importBackup(json))
        assertEquals(mapOf("Shopping" to "new", "Shopping (1)" to "old"), allNotes().associate { it.title to it.value })
    }

    // The file is gone on this phone, but the backup holds its text
    @Test
    fun noteLinkedToAMissingFileKeepsItsText() {
        addNotes(note("Linked", "copy of the file").apply { path = "/no/such/file.txt" })
        val json = export()
        deleteAllNotes()

        importBackup(json)
        val imported = allNotes().single()
        assertEquals("copy of the file", imported.value)
        assertEquals("", imported.path)
    }

    @Test
    fun failedWriteIsReported() {
        addNotes(note("One", "1"))
        val full = object : OutputStream() {
            override fun write(b: Int): Unit = throw IOException("No space left")
        }

        val result = inBackground { NotesHelper(context).exportNotes(context.notesDB.getNotes(), full) }

        assertEquals(ExportResult.EXPORT_FAIL, result)
    }
}
