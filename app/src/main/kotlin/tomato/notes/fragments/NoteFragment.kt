package tomato.notes.fragments

import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.PERMISSION_WRITE_STORAGE
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import tomato.notes.activities.MainActivity
import tomato.notes.dialogs.performNoteSecurityCheck
import tomato.notes.extensions.config
import tomato.notes.extensions.getPercentageFontSize
import tomato.notes.extensions.getPrimaryTextColor
import tomato.notes.extensions.notesDB
import tomato.notes.models.Note
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// One thread for the editor's loads, saves and file writes. They run in the order they were started, so an older save
// can never land after a newer one, and a reload never reads a note while its save is still waiting.
internal val noteIoExecutor: ExecutorService = Executors.newSingleThreadExecutor()

abstract class NoteFragment : Fragment() {
    protected var note: Note? = null
    var shouldShowLockedContent = false

    // Set by the activity when the note gets deleted while its page is still alive,
    // so the page's last save can't write to the note or its file again
    var isNoteDeleted = false

    protected fun setupLockedViews(binding: CommonNoteBinding, note: Note) {
        binding.apply {
            noteLockedLayout.beVisibleIf(note.isLocked() && !shouldShowLockedContent)
            noteLockedImage.applyColorFilter(requireContext().getProperTextColor())

            noteLockedLabel.setTextColor(requireContext().getProperTextColor())
            noteLockedLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, binding.root.context.getPercentageFontSize())

            noteLockedShow.underlineText()
            noteLockedShow.setTextColor(requireContext().getPrimaryTextColor())
            noteLockedShow.setTextSize(TypedValue.COMPLEX_UNIT_PX, binding.root.context.getPercentageFontSize())
            noteLockedShow.setOnClickListener {
                handleUnlocking()
            }
        }
    }

    // Call on the main thread: the DB write runs in the background, file exports may show permission or SAF dialogs.
    // Only the value column is written, and only while the note is not deleted (see NotesDao.updateValue).
    // onSaved runs on the main thread once the DB write is done, or right after the file export was started.
    // showSuccess false keeps the "saved" toast away, e.g. for the save on every pause.
    protected fun saveNoteValue(note: Note, content: String?, showSuccess: Boolean = true, onSaved: (() -> Unit)? = null) {
        val activity = activity ?: return
        val noteId = note.id ?: return
        val appContext = activity.applicationContext
        if (note.path.isEmpty()) {
            val value = content ?: note.value
            noteIoExecutor.execute {
                appContext.notesDB.updateValue(noteId, value)
                Handler(Looper.getMainLooper()).post {
                    if (showSuccess && !activity.isFinishing && !activity.isDestroyed) {
                        (activity as? MainActivity)?.noteSavedSuccessfully(note.title)
                    }
                    onSaved?.invoke()
                }
            }
        } else {
            // With autosave on, back leaves without the activity saving first, so the activity is already finishing
            // when TextFragment.onPause saves. Content URIs and a granted storage permission need no prompt, write those then too.
            val canExport = !activity.isDestroyed && (!activity.isFinishing || note.path.startsWith("content://") ||
                activity.hasPermission(PERMISSION_WRITE_STORAGE))
            if (content != null && canExport) {
                val displaySuccess = showSuccess && !activity.isFinishing && activity.config.displaySuccess
                (activity as? MainActivity)?.tryExportNoteValueToFile(note.path, note.title, content, displaySuccess)
                // The app keeps its own copy of the text: backups contain it, and the note still has it if the file goes away
                noteIoExecutor.execute {
                    appContext.notesDB.updateValue(noteId, content)
                }
            }
            onSaved?.invoke()
        }
    }

    fun handleUnlocking(callback: (() -> Unit)? = null) {
        // not loaded yet
        val currentNote = note ?: return
        if (callback != null && (currentNote.protectionType == PROTECTION_NONE || shouldShowLockedContent)) {
            callback()
            return
        }

        activity?.performNoteSecurityCheck(currentNote) {
            shouldShowLockedContent = true
            checkLockState()
            (activity as? MainActivity)?.updateSecureFlag()
            callback?.invoke()
        }
    }

    // Leaving the screen hides a locked note again, so coming back asks for authentication anew
    override fun onStop() {
        super.onStop()
        if (shouldShowLockedContent) {
            shouldShowLockedContent = false
            if (view != null) {
                checkLockState()
            }
        }
    }

    fun updateNoteValue(value: String) {
        note?.value = value
    }

    fun updateNotePath(path: String) {
        note?.path = path
    }

    // Keeps this page's copy of the note in sync when the activity locks or unlocks it.
    // The content stays on screen until the screen is left: the user just proved who they are, or set the lock themselves.
    fun updateProtection(protectionType: Int, protectionHash: String) {
        note?.protectionType = protectionType
        note?.protectionHash = protectionHash
        shouldShowLockedContent = true
        if (view != null) {
            checkLockState()
        }
    }

    open fun undo() {}

    open fun redo() {}

    open fun isUndoAvailable() = false

    open fun isRedoAvailable() = false

    open fun updateReadOnlyState(isReadOnly: Boolean) {}

    protected fun notifyHistoryChanged() {
        (activity as? MainActivity)?.currentNoteTextChanged(false, isUndoAvailable(), isRedoAvailable())
    }

    abstract fun checkLockState()

    interface CommonNoteBinding {
        val root: View
        val noteLockedLayout: View
        val noteLockedImage: ImageView
        val noteLockedLabel: TextView
        val noteLockedShow: TextView
    }
}
