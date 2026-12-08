package tomato.notes.dialogs

import android.content.DialogInterface.BUTTON_POSITIVE
import androidx.appcompat.app.AlertDialog
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import tomato.notes.R
import tomato.notes.activities.SimpleActivity
import tomato.notes.databinding.DialogRenameNoteBinding
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.updateWidgets
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.Note
import java.io.File

class RenameNoteDialog(val activity: SimpleActivity, val note: Note, val callback: (note: Note) -> Unit) {

    init {
        val binding = DialogRenameNoteBinding.inflate(activity.layoutInflater)
        val view = binding.root
        binding.lockedNoteTitle.setText(note.title)

        activity.getAlertDialogBuilder()
            .setPositiveButton(com.simplemobiletools.commons.R.string.ok, null)
            .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(view, this, R.string.rename_note) { alertDialog ->
                    alertDialog.showKeyboard(binding.lockedNoteTitle)
                    alertDialog.getButton(BUTTON_POSITIVE).setOnClickListener {
                        val title = binding.lockedNoteTitle.value
                        ensureBackgroundThread {
                            newTitleConfirmed(title, alertDialog)
                        }
                    }
                }
            }
    }

    // Runs on a background thread. Only the title (and the path, when the linked file is renamed too) is written,
    // so the text and everything else stored for the note stay untouched.
    private fun newTitleConfirmed(title: String, dialog: AlertDialog) {
        val noteId = note.id ?: return
        when {
            title.isEmpty() -> activity.toast(R.string.no_title)
            activity.notesDB.getNoteIdWithTitleCaseSensitiveInNotebook(title, note.notebookId) != null -> activity.toast(R.string.title_taken)
            else -> {
                val path = note.path
                // a content URI has no file name of ours to rename, only the note's title changes
                if (path.isEmpty() || path.startsWith("content://")) {
                    activity.notesDB.updateTitle(noteId, title)
                    activity.runOnUiThread {
                        note.title = title
                        dialog.dismiss()
                        callback(note)
                    }
                } else {
                    val file = File(path)
                    val newFile = File(file.parent, title)
                    if (!newFile.name.isAValidFilename()) {
                        activity.toast(com.simplemobiletools.commons.R.string.invalid_name)
                        return
                    }

                    activity.renameFile(file.absolutePath, newFile.absolutePath, false) { success, useAndroid30Way ->
                        if (success) {
                            val newPath = newFile.absolutePath
                            NotesHelper(activity).updateNote({
                                updateTitle(noteId, title)
                                updatePath(noteId, newPath)
                            }) {
                                note.title = title
                                note.path = newPath
                                dialog.dismiss()
                                callback(note)
                            }
                        } else {
                            activity.toast(com.simplemobiletools.commons.R.string.rename_file_error)
                            return@renameFile
                        }
                    }
                }

                activity.baseContext.updateWidgets()
            }
        }
    }
}
