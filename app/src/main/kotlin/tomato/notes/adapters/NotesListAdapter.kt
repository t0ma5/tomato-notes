package tomato.notes.adapters

import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.simplemobiletools.commons.extensions.beGoneIf
import com.simplemobiletools.commons.extensions.beVisibleIf
import com.simplemobiletools.commons.extensions.getColoredDrawableWithColor
import com.simplemobiletools.commons.extensions.getProperPrimaryColor
import com.simplemobiletools.commons.extensions.getProperTextColor
import tomato.notes.databinding.ItemNoteCardBinding
import tomato.notes.extensions.applyNoteCardBackground
import tomato.notes.extensions.getMutedTextColor
import tomato.notes.helpers.NotebookUnlockSession
import tomato.notes.R
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import tomato.notes.models.Notebook
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

// List diffs are calculated on this thread, so a long list never blocks the main thread
internal val listDiffExecutor = ThreadPoolExecutor(0, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>())

class NotesListAdapter(
    private var notes: MutableList<Note>,
    private var notebooksById: Map<Long, Notebook>,
    private var showNotebookName: Boolean,
    private val itemClick: (Note) -> Unit,
    private val itemsReordered: (List<Note>) -> Unit,
    private val pinToggle: ((Note) -> Unit)? = null,
    private val deleteNote: ((Note) -> Unit)? = null,
) : RecyclerView.Adapter<NotesListAdapter.ViewHolder>() {

    // Preview lines by note id, built off the main thread (see buildNotePreviews), so binding reads no files
    private var previews = emptyMap<Long, List<String>>()

    // What each shown card displays, as a hash by note id; a card is rebound only when its hash changed
    private var cardHashes = emptyMap<Long?, Int>()

    // updateGeneration drops a diff replaced by a newer update; listVersion tells that the shown list was
    // changed meanwhile (drag, swipe), which makes a diff calculated against the old list unusable
    private var updateGeneration = 0
    private var listVersion = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    class ViewHolder(val binding: ItemNoteCardBinding) : RecyclerView.ViewHolder(binding.root) {
        // TalkBack actions added on the last bind, removed before the next one
        val accessibilityActionIds = mutableListOf<Int>()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNoteCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val note = notes[position]
        val context = holder.itemView.context
        val primary = context.getProperPrimaryColor()
        val text = context.getProperTextColor()
        val muted = context.getMutedTextColor()
        holder.binding.apply {
            noteCardBody.applyNoteCardBackground()
            noteCardTitle.text = note.title
            noteCardTitle.setTextColor(text)
            // the pin sits in the top corner, so a pinned card's title stops before it
            noteCardPin.beVisibleIf(note.isPinned())
            if (note.isPinned()) {
                noteCardPin.setImageDrawable(context.resources.getColoredDrawableWithColor(R.drawable.ic_pin_vector, primary))
            }
            (noteCardTitle.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                val endMargin = if (note.isPinned()) (22 * context.resources.displayMetrics.density).toInt() else 0
                if (params.marginEnd != endMargin) {
                    params.marginEnd = endMargin
                    noteCardTitle.layoutParams = params
                }
            }
            // A locked notebook hides previews until it is unlocked in this session
            val hidePreview = note.isLocked() || !NotebookUnlockSession.canShow(notebooksById[note.notebookId])
            val previewLines = if (hidePreview) emptyList() else previews[note.id].orEmpty()
            val previewViews = listOf(noteCardPreview1, noteCardPreview2, noteCardPreview3, noteCardPreview4)
            noteCardPreviewHolder.beGoneIf(previewLines.isEmpty())
            previewViews.forEachIndexed { index, view ->
                val line = previewLines.getOrNull(index)
                view.beGoneIf(line.isNullOrBlank())
                bindPreviewLine(view, line, text)
            }
            noteCardLock.beVisibleIf(note.isLocked())
            if (note.isLocked()) {
                noteCardLock.setImageDrawable(
                    context.resources.getColoredDrawableWithColor(com.simplemobiletools.commons.R.drawable.ic_lock_vector, primary)
                )
            }
            val notebookTitle = notebooksById[note.notebookId]?.title.orEmpty()
            noteCardNotebook.text = notebookTitle
            noteCardNotebook.setTextColor(muted)
            noteCardNotebook.beVisibleIf(showNotebookName && notebookTitle.isNotEmpty())
            // TalkBack reads the card as one item: title, type (unless a text note), notebook, pinned, locked
            root.contentDescription = listOfNotNull(
                note.title.ifBlank { context.getString(R.string.a11y_untitled_note) },
                when (note.type) {
                    NoteType.TYPE_CHECKLIST -> context.getString(R.string.checklist)
                    NoteType.TYPE_COUNTER -> context.getString(R.string.counter)
                    else -> null
                },
                notebookTitle.takeIf { showNotebookName && it.isNotEmpty() },
                context.getString(R.string.a11y_pinned).takeIf { note.isPinned() },
                context.getString(R.string.a11y_note_locked).takeIf { note.isLocked() }
            ).joinToString(", ")
            // the note is looked up on each tap: a card whose look didn't change keeps its views, and so its listeners
            root.setOnClickListener { getNoteAt(holder.bindingAdapterPosition)?.let(itemClick) }
            bindAccessibilityActions(holder, note)
        }
    }

    override fun getItemCount() = notes.size

    fun getNoteAt(position: Int): Note? = notes.getOrNull(position)

    // Removes a swiped card right away, the next refresh confirms it
    fun removeNoteAt(position: Int) {
        if (position in notes.indices) {
            listVersion++
            notes.removeAt(position)
            notifyItemRemoved(position)
        }
    }

    // The swipe actions (pin and delete) and the drag (move up and down) as TalkBack actions, so they work without gestures
    private fun bindAccessibilityActions(holder: ViewHolder, note: Note) {
        val view = holder.itemView
        holder.accessibilityActionIds.forEach { ViewCompat.removeAccessibilityAction(view, it) }
        holder.accessibilityActionIds.clear()
        val context = view.context
        pinToggle?.let { toggle ->
            val label = context.getString(if (note.isPinned()) R.string.unpin else R.string.pin)
            holder.accessibilityActionIds += ViewCompat.addAccessibilityAction(view, label) { _, _ ->
                getNoteAt(holder.bindingAdapterPosition)?.let(toggle)
                true
            }
        }
        deleteNote?.let { delete ->
            val label = context.getString(com.simplemobiletools.commons.R.string.delete)
            holder.accessibilityActionIds += ViewCompat.addAccessibilityAction(view, label) { _, _ ->
                getNoteAt(holder.bindingAdapterPosition)?.let(delete)
                true
            }
        }
        holder.accessibilityActionIds += ViewCompat.addAccessibilityAction(view, context.getString(R.string.a11y_move_up)) { _, _ ->
            moveByOne(holder, -1)
        }
        holder.accessibilityActionIds += ViewCompat.addAccessibilityAction(view, context.getString(R.string.a11y_move_down)) { _, _ ->
            moveByOne(holder, 1)
        }
        holder.accessibilityActionIds.removeAll { it == View.NO_ID }
    }

    // One step of the drag: the same move and save, so a card stays among the cards with its pin state
    private fun moveByOne(holder: ViewHolder, step: Int): Boolean {
        val position = holder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION || !onItemMove(position, position + step)) {
            return false
        }
        onDragFinished()
        return true
    }

    private fun bindPreviewLine(view: TextView, line: String?, textColor: Int) {
        view.setLines(1)
        view.maxLines = 1
        view.setHorizontallyScrolling(true)
        view.ellipsize = TextUtils.TruncateAt.END
        view.text = line
        view.setTextColor(textColor)
    }

    // DiffUtil so added, removed and moved cards animate instead of the whole grid redrawing. The diff is calculated
    // on a background thread and compares ids and card hashes, never the note bodies. Emptying or first filling
    // the grid needs no diff and happens at once, so a notebook that got locked again is cleared right away.
    fun updateItems(
        newNotes: List<Note>,
        newNotebooks: Map<Long, Notebook>,
        showNotebook: Boolean,
        newPreviews: Map<Long, List<String>> = emptyMap()
    ) {
        val generation = ++updateGeneration
        val newList = newNotes.toMutableList()
        val newHashes = HashMap<Long?, Int>(newList.size)
        newList.forEach { newHashes[it.id] = cardHash(it, newNotebooks, showNotebook, newPreviews) }

        val applyNewList = {
            notes = newList
            notebooksById = newNotebooks
            showNotebookName = showNotebook
            previews = newPreviews
            cardHashes = newHashes
            listVersion++
        }

        val oldNotes = notes.toList()
        if (oldNotes.isEmpty() || newList.isEmpty()) {
            applyNewList()
            if (oldNotes.isNotEmpty()) {
                notifyItemRangeRemoved(0, oldNotes.size)
            } else if (newList.isNotEmpty()) {
                notifyItemRangeInserted(0, newList.size)
            }
            return
        }

        val oldHashes = cardHashes
        val versionAtStart = listVersion
        listDiffExecutor.execute {
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldNotes.size

                override fun getNewListSize() = newList.size

                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) = oldNotes[oldItemPosition].id == newList[newItemPosition].id

                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val oldHash = oldHashes[oldNotes[oldItemPosition].id]
                    return oldHash != null && oldHash == newHashes[newList[newItemPosition].id]
                }
            })
            mainHandler.post {
                if (generation != updateGeneration) {
                    return@post
                }

                val listChangedMeanwhile = versionAtStart != listVersion
                applyNewList()
                if (listChangedMeanwhile) {
                    notifyDataSetChanged()
                } else {
                    diff.dispatchUpdatesTo(this)
                }
            }
        }
    }

    // Everything a card shows. The body is covered by its preview lines, so two versions of a long note compare fast.
    private fun cardHash(note: Note, notebooks: Map<Long, Notebook>, showNotebook: Boolean, notePreviews: Map<Long, List<String>>): Int {
        val notebook = notebooks[note.notebookId]
        var hash = note.title.hashCode()
        hash = 31 * hash + note.type.hashCode()
        hash = 31 * hash + note.pinned
        hash = 31 * hash + note.protectionType
        hash = 31 * hash + note.notebookId.hashCode()
        hash = 31 * hash + notePreviews[note.id].hashCode()
        hash = 31 * hash + notebook?.title.hashCode()
        hash = 31 * hash + showNotebook.hashCode()
        hash = 31 * hash + NotebookUnlockSession.canShow(notebook).hashCode()
        return hash
    }

    // Pinned notes stay first, so a card moves only among cards with the same pin state
    fun onItemMove(fromPosition: Int, toPosition: Int): Boolean {
        if (fromPosition == toPosition) {
            return false
        }
        val from = notes.getOrNull(fromPosition) ?: return false
        val to = notes.getOrNull(toPosition) ?: return false
        if (from.isPinned() != to.isPinned()) {
            return false
        }
        listVersion++
        if (fromPosition < toPosition) {
            for (i in fromPosition until toPosition) {
                Collections.swap(notes, i, i + 1)
            }
        } else {
            for (i in fromPosition downTo toPosition + 1) {
                Collections.swap(notes, i, i - 1)
            }
        }
        notifyItemMoved(fromPosition, toPosition)
        return true
    }

    // A copy, as the order is saved on a background thread while this list may change again
    fun onDragFinished() {
        itemsReordered(notes.toList())
    }
}
