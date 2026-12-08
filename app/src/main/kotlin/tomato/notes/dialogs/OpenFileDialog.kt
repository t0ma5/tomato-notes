package tomato.notes.dialogs

import androidx.appcompat.app.AlertDialog
import com.simplemobiletools.commons.extensions.getAlertDialogBuilder
import com.simplemobiletools.commons.extensions.getFilenameFromPath
import com.simplemobiletools.commons.extensions.humanizePath
import com.simplemobiletools.commons.extensions.setupDialogStuff
import com.simplemobiletools.commons.extensions.showErrorToast
import com.simplemobiletools.commons.extensions.toast
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import tomato.notes.R
import tomato.notes.activities.SimpleActivity
import tomato.notes.databinding.DialogOpenFileBinding
import tomato.notes.models.Note
import tomato.notes.models.NoteFileTooLargeException
import tomato.notes.models.NoteType
import tomato.notes.models.readNoteText
import java.io.File

class OpenFileDialog(val activity: SimpleActivity, val path: String, val callback: (note: Note) -> Unit) : AlertDialog.Builder(activity) {
    private var dialog: AlertDialog? = null

    init {
        val binding = DialogOpenFileBinding.inflate(activity.layoutInflater).apply {
            openFileFilename.setText(activity.humanizePath(path))
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(com.simplemobiletools.commons.R.string.ok, null)
            .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.open_file) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val updateFileOnEdit = binding.openFileType.checkedRadioButtonId == binding.openFileUpdateFile.id
                        if (updateFileOnEdit) {
                            activity.handleSAFDialog(path) { granted ->
                                if (granted) {
                                    saveNote("", path)
                                }
                            }
                        } else {
                            readFileThenSave()
                        }
                    }
                }
            }
    }

    // The file is read off the main thread, with the same size limit as everything that comes from outside the app
    private fun readFileThenSave() {
        ensureBackgroundThread {
            val content = try {
                File(path).readNoteText()
            } catch (e: NoteFileTooLargeException) {
                activity.toast(R.string.file_too_large)
                return@ensureBackgroundThread
            } catch (e: Exception) {
                activity.showErrorToast(e)
                return@ensureBackgroundThread
            }

            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    saveNote(content, "")
                }
            }
        }
    }

    private fun saveNote(storeContent: String, storePath: String) {
        val filename = path.getFilenameFromPath()
        val note = Note(
            id = null,
            title = filename,
            value = storeContent,
            type = NoteType.TYPE_TEXT,
            path = storePath,
            protectionType = PROTECTION_NONE,
            protectionHash = ""
        )
        callback(note)
        dialog?.dismiss()
    }
}
