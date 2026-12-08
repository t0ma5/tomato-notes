package tomato.notes.helpers

import android.content.Context
import android.text.SpannableString
import android.text.style.StrikethroughSpan
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import tomato.notes.extensions.config
import tomato.notes.models.ChecklistItem
import tomato.notes.models.CounterItem
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.lang.reflect.Type

private const val PREVIEW_LINE_COUNT = 4

// Gson is thread-safe, so the previews and the search share one instance instead of creating one per note
internal val notesGson = Gson()
internal val checklistItemListType: Type = object : TypeToken<List<ChecklistItem>>() {}.type
internal val counterItemListType: Type = object : TypeToken<List<CounterItem>>() {}.type

// The preview lines of every note that isn't locked itself, keyed by note id. It reads linked files and parses
// checklists, so call it off the main thread; the list adapter then only looks the lines up while binding.
fun buildNotePreviews(context: Context, notes: List<Note>): Map<Long, List<String>> {
    val previews = HashMap<Long, List<String>>(notes.size)
    notes.forEach { note ->
        val id = note.id ?: return@forEach
        val lines = note.previewLines(context)
        if (lines.isNotEmpty()) {
            previews[id] = lines
        }
    }
    return previews
}

// May read the note's linked file, so call it off the main thread
fun Note.previewLines(context: Context): List<String> {
    if (isLocked()) {
        return emptyList()
    }

    return when (type) {
        NoteType.TYPE_TEXT -> {
            getNoteStoredValue(context)
                ?.lineSequence()
                ?.map { it.trimEnd() }
                ?.filter { it.isNotBlank() }
                ?.take(PREVIEW_LINE_COUNT)
                ?.toList()
                .orEmpty()
        }
        NoteType.TYPE_CHECKLIST -> checklistPreviewItems(context).map { "• ${it.title}" }
        NoteType.TYPE_COUNTER -> {
            val rawValue = getNoteStoredValue(context)?.ifEmpty { "[]" } ?: "[]"
            val items = try {
                notesGson.fromJson<List<CounterItem>>(rawValue, counterItemListType) ?: listOf()
            } catch (e: Exception) {
                listOf()
            }
            items.asSequence().filter { it.title != null }.take(PREVIEW_LINE_COUNT).map { "${it.title}: ${it.count}" }.toList()
        }
    }
}

fun Note.previewText(context: Context): CharSequence? {
    if (isLocked()) {
        return null
    }

    return when (type) {
        NoteType.TYPE_TEXT,
        NoteType.TYPE_COUNTER -> previewLines(context).joinToString(separator = "\n").ifBlank { null }
        NoteType.TYPE_CHECKLIST -> {
            val items = checklistPreviewItems(context)
            if (items.isEmpty()) {
                return null
            }
            val linePrefix = "• "
            val stringifiedItems = items.joinToString(separator = System.lineSeparator()) {
                "${linePrefix}${it.title}"
            }
            val formattedText = SpannableString(stringifiedItems)
            var currentPos = 0
            items.forEach { item ->
                currentPos += linePrefix.length
                if (item.isDone) {
                    formattedText.setSpan(StrikethroughSpan(), currentPos, currentPos + item.title.length, 0)
                }
                currentPos += item.title.length
                currentPos += System.lineSeparator().length
            }
            formattedText
        }
    }
}

private fun Note.checklistPreviewItems(context: Context): List<ChecklistItem> {
    var items = try {
        notesGson.fromJson<List<ChecklistItem>>(getNoteStoredValue(context), checklistItemListType) ?: listOf()
    } catch (e: Exception) {
        listOf()
    }
    items = ChecklistItem.displayOrder(
        items.filter { it.title != null },
        context.config.getChecklistSorting(id),
        context.config.moveDoneChecklistItems
    )
    return items.take(PREVIEW_LINE_COUNT)
}
