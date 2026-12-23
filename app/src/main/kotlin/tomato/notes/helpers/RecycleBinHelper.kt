package tomato.notes.helpers

import android.app.Activity
import android.view.View
import com.google.android.material.snackbar.Snackbar
import com.simplemobiletools.commons.extensions.getProperBackgroundColor
import com.simplemobiletools.commons.extensions.getProperTextColor
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import tomato.notes.extensions.config
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.updateWidgets
import tomato.notes.extensions.widgetsDB
import tomato.notes.models.Note

class RecycleBinHelper(private val context: android.content.Context) {
    fun deleteNote(note: Note, callback: (() -> Unit)? = null) {
        ensureBackgroundThread {
            val noteId = note.id
            if (noteId != null) {
                // Widgets of a trashed note stay, showing a "deleted" state, so they come back on restore
                if (context.config.useRecycleBin) {
                    context.notesDB.updateDeletedTs(noteId, System.currentTimeMillis())
                } else {
                    context.notesDB.deleteNote(note)
                    context.widgetsDB.deleteNoteWidgets(noteId)
                }
                context.updateWidgets()
            }
            callback?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }
    }

    fun restoreNote(note: Note, callback: (() -> Unit)? = null) {
        ensureBackgroundThread {
            val noteId = note.id ?: return@ensureBackgroundThread
            context.notesDB.restoreNote(noteId)
            context.updateWidgets()
            callback?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }
    }

    fun permanentlyDeleteNote(note: Note, callback: (() -> Unit)? = null) {
        ensureBackgroundThread {
            context.notesDB.deleteNote(note)
            note.id?.let { context.widgetsDB.deleteNoteWidgets(it) }
            context.updateWidgets()
            callback?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }
    }

    fun emptyRecycleBin(callback: (() -> Unit)? = null) {
        ensureBackgroundThread {
            deleteNoteWidgets(context.notesDB.getDeletedNotes())
            context.notesDB.permanentlyDeleteAllDeletedNotes()
            context.updateWidgets()
            callback?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }
    }

    fun emptyOldItems(callback: (() -> Unit)? = null) {
        ensureBackgroundThread {
            val cutoff = System.currentTimeMillis() - RECYCLE_BIN_RETENTION_MS
            val oldNotes = context.notesDB.getDeletedNotes().filter { it.deletedTs < cutoff }
            deleteNoteWidgets(oldNotes)
            context.notesDB.permanentlyDeleteNotesOlderThan(cutoff)
            if (oldNotes.isNotEmpty()) {
                context.updateWidgets()
            }
            callback?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }
    }

    // Only for notes that are removed for good, trashed notes keep their widgets
    private fun deleteNoteWidgets(notes: List<Note>) {
        notes.forEach { note ->
            note.id?.let { context.widgetsDB.deleteNoteWidgets(it) }
        }
    }

    fun hasItems(callback: (Boolean) -> Unit) {
        ensureBackgroundThread {
            val hasItems = context.notesDB.getDeletedNoteCount() > 0
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                callback(hasItems)
            }
        }
    }
}

// "Act, then offer Undo": shown right after something was moved to the Recycle bin. Colors are the inverse
// of the screen's commons colors, so the bar stays readable with any custom or system theme.
fun Activity.showUndoSnackbar(root: View, message: String, anchor: View? = null, onUndo: () -> Unit) {
    if (isFinishing || isDestroyed) {
        return
    }

    val background = getProperBackgroundColor()
    Snackbar.make(root, message, Snackbar.LENGTH_LONG).apply {
        setBackgroundTint(getProperTextColor())
        setTextColor(background)
        setActionTextColor(background)
        if (anchor?.visibility == View.VISIBLE) {
            setAnchorView(anchor)
        }
        setAction(com.simplemobiletools.commons.R.string.undo) { onUndo() }
        show()
    }
}
