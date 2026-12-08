package tomato.notes.dialogs

import androidx.appcompat.app.AlertDialog
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import tomato.notes.R
import tomato.notes.activities.SimpleActivity
import tomato.notes.databinding.DialogImportFolderBinding
import tomato.notes.extensions.config
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.parseChecklistItems
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.MAX_NOTE_FILE_BYTES
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import tomato.notes.models.readNoteText
import java.io.File

class ImportFolderDialog(val activity: SimpleActivity, val path: String, val callback: () -> Unit) : AlertDialog.Builder(activity) {
    private var dialog: AlertDialog? = null

    init {
        val binding = DialogImportFolderBinding.inflate(activity.layoutInflater).apply {
            openFileFilename.setText(activity.humanizePath(path))
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(com.simplemobiletools.commons.R.string.ok, null)
            .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.import_folder) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val updateFilesOnEdit = binding.openFileType.checkedRadioButtonId == R.id.open_file_update_file
                        if (updateFilesOnEdit) {
                            // asked once for the folder, before any note is linked to a file in it
                            activity.handleSAFDialog(path) { granted ->
                                if (granted) {
                                    ensureBackgroundThread {
                                        saveFolder(true)
                                    }
                                }
                            }
                        } else {
                            ensureBackgroundThread {
                                saveFolder(false)
                            }
                        }
                    }
                }
            }
    }

    private fun saveFolder(updateFilesOnEdit: Boolean) {
        val folder = File(path)
        var failedFiles = 0
        folder.listFiles { file ->
            val filename = file.path.getFilenameFromPath()
            when {
                file.isDirectory -> false
                filename.isMediaFile() -> false
                file.length() > MAX_NOTE_FILE_BYTES -> false
                activity.notesDB.getNoteIdWithTitleInNotebook(filename, activity.config.currentNotebookId) != null -> false
                else -> true
            }
        }?.forEach {
            // one unreadable file must not stop the rest of the folder
            val fileText = try {
                it.readNoteText()
            } catch (e: Exception) {
                failedFiles++
                return@forEach
            }

            val storePath = if (updateFilesOnEdit) it.absolutePath else ""
            val title = it.absolutePath.getFilenameFromPath()
            val value = if (updateFilesOnEdit) "" else fileText
            val trimmedText = fileText.trim()
            if (trimmedText.parseChecklistItems() != null) {
                saveNote(title.substringBeforeLast('.'), trimmedText, NoteType.TYPE_CHECKLIST, "")
            } else {
                saveNote(title, value, NoteType.TYPE_TEXT, storePath)
            }
        }

        activity.runOnUiThread {
            if (failedFiles > 0) {
                activity.toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
            }
            callback()
            dialog?.dismiss()
        }
    }

    private fun saveNote(title: String, value: String, type: NoteType, path: String) {
        val note = Note(
            id = null,
            notebookId = activity.config.currentNotebookId,
            title = title,
            value = value,
            type = type,
            path = path,
            protectionType = PROTECTION_NONE,
            protectionHash = ""
        )
        NotesHelper(activity).insertOrUpdateNote(note)
    }
}
