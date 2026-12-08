package tomato.notes.models

import android.content.Context
import android.net.Uri
import androidx.room.*
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

// Size limit for a file or shared content that becomes one note
const val MAX_NOTE_FILE_BYTES = 1000 * 1000

class NoteFileTooLargeException : IOException("File too large")

// Reads text that comes from outside the app (opened files, content URIs) without trusting its reported size:
// stops and throws NoteFileTooLargeException once more than maxBytes arrived. The caller closes the stream.
fun InputStream.readNoteText(maxBytes: Int = MAX_NOTE_FILE_BYTES): String {
    val bytes = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    var total = 0
    while (true) {
        val read = read(chunk)
        if (read == -1) {
            break
        }

        total += read
        if (total > maxBytes) {
            throw NoteFileTooLargeException()
        }
        bytes.write(chunk, 0, read)
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

fun File.readNoteText(maxBytes: Int = MAX_NOTE_FILE_BYTES): String = inputStream().use { it.readNoteText(maxBytes) }

/**
 * Represents a note.
 *
 * @property value The content of the note. Could be plain text or [ChecklistItem]
 * @property type The type of the note. Should be one of the [NoteType] enum entries.
 */
@Serializable
@Entity(tableName = "notes", indices = [(Index(value = ["id"], unique = true))])
@TypeConverters(NoteTypeConverter::class)
data class Note(
    @PrimaryKey(autoGenerate = true) var id: Long? = null,
    @ColumnInfo(name = "notebook_id") var notebookId: Long = 1L,
    @ColumnInfo(name = "title") var title: String,
    @ColumnInfo(name = "value") var value: String,
    @ColumnInfo(name = "type") var type: NoteType,
    @ColumnInfo(name = "path") var path: String,
    @ColumnInfo(name = "protection_type") var protectionType: Int,
    @ColumnInfo(name = "protection_hash") var protectionHash: String,
    @ColumnInfo(name = "pinned", defaultValue = "0") var pinned: Int = 0,
    @ColumnInfo(name = "deleted_ts", defaultValue = "0") var deletedTs: Long = 0L,
    @ColumnInfo(name = "tags", defaultValue = "") var tags: String = "",
    @ColumnInfo(name = "is_read_only", defaultValue = "0") var isReadOnly: Boolean = false,
    @ColumnInfo(name = "sort_order", defaultValue = "0") var sortOrder: Int = 0
) {
    @Ignore
    var notebookTitle: String? = null

    fun getNoteStoredValue(context: Context): String? {
        return if (path.isNotEmpty()) {
            try {
                if (path.startsWith("content://")) {
                    context.contentResolver.openInputStream(Uri.parse(path))?.use { it.bufferedReader().readText() }
                } else {
                    File(path).readText()
                }
            } catch (e: Exception) {
                null
            }
        } else {
            value
        }
    }

    fun isLocked() = protectionType != PROTECTION_NONE

    fun isPinned() = pinned != 0

    fun isDeleted() = deletedTs > 0L

    fun tagList(): List<String> = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun formattedTags(): String = tagList().joinToString(" · ")

    fun setTagList(values: List<String>) {
        tags = values.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(",")
    }
}
