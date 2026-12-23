package tomato.notes

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import com.simplemobiletools.commons.helpers.PROTECTION_PIN
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.widgetsDB
import tomato.notes.models.NoteType
import java.io.File

// Creates notes.db the way an older version of the app left it, opens it with the current app and checks that
// every note is still there. Room itself checks the updated tables and fails the test when one doesn't fit.
class DatabaseUpdateTest : NotesTest() {

    @Test
    fun updateFromVersion1() = checkUpdate(1)

    @Test
    fun updateFromVersion4() = checkUpdate(4)

    @Test
    fun updateFromVersion6() = checkUpdate(6)

    @Test
    fun updateFromVersion9() = checkUpdate(9)

    @Test
    fun updateFromVersion10() = checkUpdate(10)

    @Test
    fun version10KeepsPinsTagsTrashAndOrder() {
        createDatabase(10) { db ->
            db.insertRow(
                "notes", "id" to 1, "notebook_id" to 7, "title" to "Pinned", "value" to "a", "type" to 0, "path" to "",
                "protection_type" to PROTECTION_NONE, "protection_hash" to "", "pinned" to 1, "tags" to "home,work",
                "is_read_only" to 1, "sort_order" to 5
            )
            db.insertRow(
                "notes", "id" to 2, "notebook_id" to 7, "title" to "Trashed", "value" to "b", "type" to 0, "path" to "",
                "protection_type" to PROTECTION_NONE, "protection_hash" to "", "deleted_ts" to 123456L, "sort_order" to 6
            )
        }

        inBackground {
            val pinned = context.notesDB.getNotes().single()
            assertEquals("Pinned", pinned.title)
            assertTrue(pinned.isPinned())
            assertTrue(pinned.isReadOnly)
            assertEquals(listOf("home", "work"), pinned.tagList())
            assertEquals(5, pinned.sortOrder)

            val trashed = context.notesDB.getDeletedNotes().single()
            assertEquals("Trashed", trashed.title)
            assertEquals("b", trashed.value)
            assertEquals(123456L, trashed.deletedTs)
        }
    }

    @Test
    fun version10DropsOnlyNotebookWidgets() {
        createDatabase(10) { db ->
            val colors = arrayOf("widget_bg_color" to 1, "widget_text_color" to 2, "widget_show_title" to 1)
            db.insertRow("widgets", "id" to 1, "widget_id" to 11, "note_id" to 3, "notebook_id" to 0, *colors)
            db.insertRow("widgets", "id" to 2, "widget_id" to 12, "note_id" to 0, "notebook_id" to 4, *colors)
        }

        inBackground {
            assertEquals(3L, context.widgetsDB.getWidgetWithWidgetId(11)?.noteId)
            assertNull(context.widgetsDB.getWidgetWithWidgetId(12))
        }
    }

    private fun checkUpdate(from: Int) {
        createDatabase(from) { db ->
            val hasLocks = from >= 3
            val notebook = if (from >= 5) arrayOf<Pair<String, Any>>("notebook_id" to 1) else emptyArray()
            fun lock(type: Int, hash: String) =
                if (hasLocks) arrayOf<Pair<String, Any>>("protection_type" to type, "protection_hash" to hash) else emptyArray()
            db.insertRow(
                "notes", "id" to 1, "title" to "Text", "value" to "First line\nSecond \u00e9 line", "type" to 0, "path" to "",
                *lock(PROTECTION_NONE, ""), *notebook
            )
            db.insertRow(
                "notes", "id" to 2, "title" to "List", "value" to CHECKLIST, "type" to 1, "path" to "/sdcard/list.txt",
                *lock(PROTECTION_PIN, "hash"), *notebook
            )
            val colors = if (from >= 2) arrayOf<Pair<String, Any>>("widget_bg_color" to 1, "widget_text_color" to 2) else emptyArray()
            val showTitle = if (from >= 4) arrayOf<Pair<String, Any>>("widget_show_title" to 1) else emptyArray()
            db.insertRow("widgets", "id" to 1, "widget_id" to 21, "note_id" to 2, *colors, *showTitle)
        }

        inBackground {
            assertEquals(2, context.notesDB.getNoteCount())

            val text = context.notesDB.getNoteWithId(1)!!
            assertEquals("Text", text.title)
            assertEquals("First line\nSecond \u00e9 line", text.value)
            assertEquals(NoteType.TYPE_TEXT, text.type)
            assertEquals(false, text.isLocked())
            assertEquals(false, text.isDeleted())

            val list = context.notesDB.getNoteWithId(2)!!
            assertEquals(CHECKLIST, list.value)
            assertEquals(NoteType.TYPE_CHECKLIST, list.type)
            assertEquals("/sdcard/list.txt", list.path)
            if (from >= 3) {
                assertEquals(PROTECTION_PIN, list.protectionType)
                assertEquals("hash", list.protectionHash)
            }

            val widget = context.widgetsDB.getWidgetWithWidgetId(21)
            assertNotNull(widget)
            assertEquals(2L, widget!!.noteId)

            // The updated database takes new notes
            val newId = context.notesDB.insertOrUpdate(note("New"))
            assertTrue(newId > 2)
        }
    }

    private fun createDatabase(version: Int, fill: (SQLiteDatabase) -> Unit) {
        val file = context.getDatabasePath("notes.db")
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            if (version == 1) {
                VERSION_1.forEach { db.execSQL(it) }
            } else {
                // The schema files Room wrote when those versions were current
                val schema = JSONObject(File("schemas/tomato.notes.databases.NotesDatabase/$version.json").readText())
                val entities = schema.getJSONObject("database").getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) {
                        db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
            }
            fill(db)
            db.version = version
        }
    }

    private fun SQLiteDatabase.insertRow(table: String, vararg columns: Pair<String, Any>) {
        val values = ContentValues()
        columns.forEach { (name, value) ->
            when (value) {
                is Int -> values.put(name, value)
                is Long -> values.put(name, value)
                else -> values.put(name, value.toString())
            }
        }
        insertOrThrow(table, null, values)
    }

    companion object {
        private const val CHECKLIST = """[{"id":1,"dateCreated":10,"title":"Milk","isDone":true}]"""

        // From before Room wrote schema files
        private val VERSION_1 = listOf(
            "CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, value TEXT NOT NULL, type INTEGER NOT NULL, path TEXT NOT NULL)",
            "CREATE UNIQUE INDEX index_notes_id ON notes (id)",
            "CREATE TABLE widgets (id INTEGER PRIMARY KEY AUTOINCREMENT, widget_id INTEGER NOT NULL, note_id INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX index_widgets_widget_id ON widgets (widget_id)"
        )
    }
}
