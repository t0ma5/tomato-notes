package tomato.notes.helpers

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import com.google.android.material.search.SearchView
import com.simplemobiletools.commons.extensions.adjustAlpha
import com.simplemobiletools.commons.extensions.applyColorFilter
import com.simplemobiletools.commons.extensions.getProperBackgroundColor
import com.simplemobiletools.commons.extensions.getProperTextColor
import com.simplemobiletools.commons.helpers.MEDIUM_ALPHA
import tomato.notes.R
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.notebooksDB
import tomato.notes.models.ChecklistItem
import tomato.notes.models.CounterItem
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import tomato.notes.models.Notebook
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class NoteSearchResult(
    val notebook: Notebook? = null,
    val note: Note? = null,
    val title: String,
    val subtitle: String
) {
    val isNotebook get() = notebook != null
}

// Paints a Material SearchView with the commons colors instead of the theme's surface colors, so it matches
// the rest of the app with any color scheme. Internal parts are looked up by name and skipped if missing.
fun SearchView.applyProperColors() {
    val backgroundColor = context.getProperBackgroundColor()
    val textColor = context.getProperTextColor()

    findMaterialView("open_search_view_background")?.setBackgroundColor(backgroundColor)
    findMaterialView("open_search_view_divider")?.setBackgroundColor(textColor.adjustAlpha(0.2f))
    (findMaterialView("open_search_view_clear_button") as? ImageView)?.applyColorFilter(textColor)
    editText.setTextColor(textColor)
    editText.setHintTextColor(textColor.adjustAlpha(MEDIUM_ALPHA))
    toolbar.navigationIcon?.applyColorFilter(textColor)
}

@SuppressLint("DiscouragedApi")
private fun SearchView.findMaterialView(name: String): View? {
    val id = resources.getIdentifier(name, "id", context.packageName)
    return if (id != 0) findViewById(id) else null
}

const val SEARCH_DEBOUNCE_MS = 250L

// All searches of the app run one at a time on this thread; it ends after being idle for a while
private val searchExecutor = ThreadPoolExecutor(0, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>())

// One per search screen, used from the main thread. A new request (or cancel) drops the one still waiting for its
// delay and makes the running one stale: its scan stops early and its results are never delivered.
class NoteSearchRunner {
    private val handler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private var pending: Runnable? = null

    // work runs on the search thread and should poll isStale; onResults runs on the main thread
    fun submit(delayMs: Long, work: (isStale: () -> Boolean) -> List<NoteSearchResult>, onResults: (List<NoteSearchResult>) -> Unit) {
        cancel()
        val id = generation.get()
        val start = Runnable {
            pending = null
            searchExecutor.execute {
                val isStale = { generation.get() != id }
                if (isStale()) {
                    return@execute
                }
                val results = work(isStale)
                handler.post {
                    if (!isStale()) {
                        onResults(results)
                    }
                }
            }
        }
        pending = start
        handler.postDelayed(start, delayMs)
    }

    fun cancel() {
        generation.incrementAndGet()
        pending?.let { handler.removeCallbacks(it) }
        pending = null
    }
}

class NoteSearchHelper(private val context: Context) {
    // A notebookId above 0 searches only that notebook, so its notes are the only ones loaded.
    // isStale is polled between notes; a search that went stale returns an empty list.
    fun search(query: String, notebookId: Long = 0L, isStale: () -> Boolean = { false }): List<NoteSearchResult> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            return emptyList()
        }

        val results = mutableListOf<NoteSearchResult>()
        val notebooks = context.notebooksDB.getNotebooks()
        val notebooksById = notebooks.associateBy { it.id }

        notebooks.filter { (notebookId <= 0L || it.id == notebookId) && it.title.lowercase().contains(needle) }.forEach { notebook ->
            results.add(
                NoteSearchResult(
                    notebook = notebook,
                    title = notebook.title,
                    subtitle = context.getString(R.string.notebooks)
                )
            )
        }

        val isAsciiNeedle = needle.all { it.code < 128 }
        val isPlainNeedle = needle.all { it.code < 128 && (it.isLetterOrDigit() || it == ' ') }
        for (note in getNotes(notebookId)) {
            if (isStale()) {
                return emptyList()
            }

            val notebook = notebooksById[note.notebookId]
            // Notes in a locked notebook stay out of search, titles and tags included, until it is unlocked
            if (!NotebookUnlockSession.canShow(notebook)) {
                continue
            }

            val includeBody = notebook?.isLocked() != true && !note.isLocked()
            if (matches(note, needle, includeBody, isAsciiNeedle, isPlainNeedle)) {
                results.add(
                    NoteSearchResult(
                        note = note,
                        title = note.title,
                        subtitle = notebook?.title ?: context.getString(R.string.notebooks)
                    )
                )
            }
        }

        return results
    }

    fun notesWithTag(tag: String, notebookId: Long = 0L): List<NoteSearchResult> {
        val needle = tag.trim().lowercase()
        if (needle.isEmpty()) {
            return emptyList()
        }

        val notebooksById = context.notebooksDB.getNotebooks().associateBy { it.id }
        return getVisibleNotes(notebooksById, notebookId).filter { note ->
            note.tagList().any { it.lowercase() == needle }
        }.map { note ->
            NoteSearchResult(
                note = note,
                title = note.title,
                subtitle = listOfNotNull(notebooksById[note.notebookId]?.title, note.formattedTags().ifEmpty { null }).joinToString(" · ")
            )
        }
    }

    fun allTags(): List<String> {
        val notebooksById = context.notebooksDB.getNotebooks().associateBy { it.id }
        return getVisibleNotes(notebooksById)
            .flatMap { it.tagList() }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
    }

    private fun getNotes(notebookId: Long) = if (notebookId > 0L) context.notesDB.getNotesInNotebook(notebookId) else context.notesDB.getNotes()

    private fun getVisibleNotes(notebooksById: Map<Long?, Notebook>, notebookId: Long = 0L): List<Note> {
        return getNotes(notebookId).filter { NotebookUnlockSession.canShow(notebooksById[it.notebookId]) }
    }

    // The cheap checks go first: the title and tags, then the raw stored text, and only then parsing a checklist or counter
    private fun matches(note: Note, needle: String, includeBody: Boolean, isAsciiNeedle: Boolean, isPlainNeedle: Boolean): Boolean {
        if (note.title.lowercase().contains(needle) || note.tags.lowercase().contains(needle)) {
            return true
        }
        if (!includeBody) {
            return false
        }

        val stored = note.getNoteStoredValue(context) ?: note.value
        // An ASCII needle is compared in place; other needles need the lowercased copy to match as before
        val rawContains = { if (isAsciiNeedle) stored.contains(needle, ignoreCase = true) else stored.lowercase().contains(needle) }
        if (note.type == NoteType.TYPE_TEXT) {
            return rawContains()
        }

        // Checklists and counters are stored as JSON, which keeps letters, digits and spaces as typed. So when the raw
        // text doesn't contain such a needle no title can; a raw hit may be a JSON key, so the titles decide.
        if (isPlainNeedle && !rawContains()) {
            return false
        }
        return try {
            val titles = if (note.type == NoteType.TYPE_CHECKLIST) {
                notesGson.fromJson<List<ChecklistItem>>(stored.ifEmpty { "[]" }, checklistItemListType)?.map { it.title }
            } else {
                notesGson.fromJson<List<CounterItem>>(stored.ifEmpty { "[]" }, counterItemListType)?.map { it.title }
            }
            titles.orEmpty().any { it.lowercase().contains(needle) }
        } catch (_: Exception) {
            rawContains()
        }
    }
}

