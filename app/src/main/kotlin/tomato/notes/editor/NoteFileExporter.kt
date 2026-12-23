package tomato.notes.editor

import android.accounts.NetworkErrorException
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.simplemobiletools.commons.dialogs.RadioGroupDialog
import com.simplemobiletools.commons.extensions.getDocumentFile
import com.simplemobiletools.commons.extensions.getFilenameFromPath
import com.simplemobiletools.commons.extensions.hasPermission
import com.simplemobiletools.commons.extensions.hideKeyboard
import com.simplemobiletools.commons.extensions.needsStupidWritePermissions
import com.simplemobiletools.commons.extensions.showErrorToast
import com.simplemobiletools.commons.extensions.toast
import com.simplemobiletools.commons.helpers.PERMISSION_WRITE_STORAGE
import com.simplemobiletools.commons.models.RadioItem
import tomato.notes.R
import tomato.notes.activities.SimpleActivity
import tomato.notes.dialogs.ExportFileDialog
import tomato.notes.fragments.noteIoExecutor
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.io.File

// Writes notes to files: "Export as file", and saving a note that is linked to a file.
// getNoteValue is the open note's content as it is on screen, onNoteExported runs after the note's row was updated.
class NoteFileExporter(
    private val activity: SimpleActivity,
    private val getNote: () -> Note,
    private val getNoteValue: () -> String,
    private val onNoteExported: (noteId: Long, path: String, text: String) -> Unit
) {
    fun tryExportAsFile() {
        activity.hideKeyboard()
        if (activity.hasPermission(PERMISSION_WRITE_STORAGE)) {
            exportAsFile()
        } else {
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "text/*"
                putExtra(Intent.EXTRA_TITLE, "${getNote().title.removeSuffix(".txt")}.txt")
                addCategory(Intent.CATEGORY_OPENABLE)

                try {
                    activity.startActivityForResult(this, PICK_FILE_INTENT)
                } catch (e: ActivityNotFoundException) {
                    activity.toast(com.simplemobiletools.commons.R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: NetworkErrorException) {
                    activity.toast(activity.getString(R.string.cannot_load_over_internet), Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    activity.showErrorToast(e)
                }
            }
        }
    }

    // The place picked in the system's file picker, see tryExportAsFile
    fun exportToPickedFile(uri: Uri) {
        val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        activity.applicationContext.contentResolver.takePersistableUriPermission(uri, takeFlags)
        showLinkFileDialog(uri.toString(), getNoteValue())
    }

    fun writeToFile(path: String, title: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)? = null) {
        if (path.startsWith("content://")) {
            writeToUri(Uri.parse(path), title, content, showSuccessToasts, callback)
        } else {
            activity.handlePermission(PERMISSION_WRITE_STORAGE) {
                if (it) {
                    writeToPath(path, content, showSuccessToasts, callback)
                } else {
                    callback?.invoke(false)
                }
            }
        }
    }

    private fun exportAsFile() {
        ExportFileDialog(activity, getNote()) {
            val note = getNote()
            val textToExport = getNoteValue()
            if (textToExport.isEmpty()) {
                activity.toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
            } else if (note.type == NoteType.TYPE_TEXT) {
                showLinkFileDialog(it, textToExport)
            } else {
                writeToFile(it, note.title, textToExport, true)
            }
        }
    }

    // Asks whether the note stays linked to the exported file
    private fun showLinkFileDialog(exportPath: String, textToExport: String) {
        val items = arrayListOf(
            RadioItem(EXPORT_FILE_SYNC, activity.getString(R.string.update_file_at_note)),
            RadioItem(EXPORT_FILE_NO_SYNC, activity.getString(R.string.only_export_file_content))
        )

        RadioGroupDialog(activity, items) {
            val syncFile = it as Int == EXPORT_FILE_SYNC
            // the note may be swiped away or reloaded while the file is written in the background
            val note = getNote()
            val noteId = note.id ?: return@RadioGroupDialog
            writeToFile(exportPath, note.title, textToExport, true) { exportedSuccessfully ->
                if (exportedSuccessfully) {
                    // The text is stored for linked notes too: backups contain it, and the note still has it if the file goes away
                    val newPath = if (syncFile) exportPath else ""
                    NotesHelper(activity).updateNote({
                        updatePath(noteId, newPath)
                        updateValue(noteId, textToExport)
                    }) {
                        note.path = newPath
                        note.value = textToExport
                        onNoteExported(noteId, newPath, textToExport)
                    }
                }
            }
        }
    }

    private fun writeToPath(path: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)?) {
        val write = {
            runWrite(path.getFilenameFromPath(), showSuccessToasts, callback) {
                writeTextToPath(path, content)
            }
        }

        // SD card and USB storage before Android 11 are written through a folder the user has to grant first
        if (activity.needsStupidWritePermissions(path)) {
            activity.handleSAFDialog(path) { granted ->
                if (granted) {
                    write()
                } else {
                    callback?.invoke(false)
                }
            }
        } else {
            write()
        }
    }

    // Blocking, call it off the main thread. Returns false after showing its own toast, throws on I/O errors.
    private fun writeTextToPath(path: String, content: String): Boolean {
        val file = File(path)
        if (file.isDirectory) {
            activity.toast(com.simplemobiletools.commons.R.string.name_taken)
            return false
        }

        if (!activity.needsStupidWritePermissions(path)) {
            file.writeText(content)
            return true
        }

        val document = if (file.exists()) {
            activity.getDocumentFile(path)
        } else {
            file.parent?.let { activity.getDocumentFile(it) }?.createFile("", path.getFilenameFromPath())
        }

        if (document == null) {
            // no folder access was granted (or it was taken away), so say it instead of dropping the text silently
            activity.toast(R.string.file_write_no_access, Toast.LENGTH_LONG)
            return false
        }

        activity.contentResolver.openOutputStream(document.uri, "wt")!!.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
        }
        return true
    }

    private fun writeToUri(uri: Uri, title: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)?) {
        runWrite(title, showSuccessToasts, callback) {
            activity.contentResolver.openOutputStream(uri, "rwt")!!.bufferedWriter().use { out ->
                out.write(content)
            }
            true
        }
    }

    // Runs the write on the editor's I/O thread, so the main thread never waits for storage (or a cloud provider)
    // and writes to the same file keep their order. The callback and the success toast come back on the main thread.
    private fun runWrite(title: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)?, write: () -> Boolean) {
        noteIoExecutor.execute {
            val success = try {
                write()
            } catch (e: Exception) {
                activity.showErrorToast(e)
                false
            }

            activity.runOnUiThread {
                if (success && showSuccessToasts) {
                    activity.toast(String.format(activity.getString(R.string.note_exported_successfully), title))
                }
                callback?.invoke(success)
            }
        }
    }

    companion object {
        const val PICK_FILE_INTENT = 2

        private const val EXPORT_FILE_SYNC = 1
        private const val EXPORT_FILE_NO_SYNC = 2
    }
}
