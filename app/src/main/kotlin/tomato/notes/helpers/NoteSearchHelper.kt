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
import tomato.notes.extensions.notesDB
import tomato.notes.models.ChecklistItem
import tomato.notes.models.CounterItem
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class NoteSearchResult(
    val note: Note,
    val title: String,
    val subtitle: String
)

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
    // isStale is polled between notes; a search that went stale returns an empty list.
    fun search(query: String, isStale: () -> Boolean = { false }): List<NoteSearchResult> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            return emptyList()
        }

        val results = mutableListOf<NoteSearchResult>()
        val isAsciiNeedle = needle.all { it.code < 128 }
        val isPlainNeedle = needle.all { it.code < 128 && (it.isLetterOrDigit() || it == ' ') }
        for (note in context.notesDB.getNotes()) {
            if (isStale()) {
                return emptyList()
            }

            if (matches(note, needle, includeBody = !note.isLocked(), isAsciiNeedle, isPlainNeedle)) {
                results.add(getResult(note))
            }
        }

        return results
    }

    fun notesWithTag(tag: String): List<NoteSearchResult> {
        val needle = tag.trim().lowercase()
        if (needle.isEmpty()) {
            return emptyList()
        }

        return context.notesDB.getNotes().filter { note ->
            note.tagList().any { it.lowercase() == needle }
        }.map { getResult(it) }
    }

    fun allTags(): List<String> {
        return context.notesDB.getNotes()
            .flatMap { it.tagList() }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
    }

    private fun getResult(note: Note) = NoteSearchResult(note, note.title, note.formattedTags())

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

