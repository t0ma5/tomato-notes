package tomato.notes.editor

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.simplemobiletools.commons.dialogs.FilePickerDialog
import com.simplemobiletools.commons.dialogs.RadioGroupDialog
import com.simplemobiletools.commons.extensions.getFilenameFromContentUri
import com.simplemobiletools.commons.extensions.getFilenameFromPath
import com.simplemobiletools.commons.extensions.getRealPathFromURI
import com.simplemobiletools.commons.extensions.hasPermission
import com.simplemobiletools.commons.extensions.hideKeyboard
import com.simplemobiletools.commons.extensions.isMediaFile
import com.simplemobiletools.commons.extensions.showErrorToast
import com.simplemobiletools.commons.extensions.toast
import com.simplemobiletools.commons.helpers.PERMISSION_READ_STORAGE
import com.simplemobiletools.commons.helpers.PERMISSION_WRITE_STORAGE
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import com.simplemobiletools.commons.models.RadioItem
import tomato.notes.R
import tomato.notes.activities.SimpleActivity
import tomato.notes.dialogs.ImportFolderDialog
import tomato.notes.dialogs.OpenFileDialog
import tomato.notes.extensions.parseChecklistItems
import tomato.notes.models.MAX_NOTE_FILE_BYTES
import tomato.notes.models.Note
import tomato.notes.models.NoteFileTooLargeException
import tomato.notes.models.readNoteText
import java.io.File

// Turns files into notes: "Open file", "Import folder" and files other apps open with this one.
// createNote offers a new note filled with the file's content, onFolderImported runs after a folder was added.
class NoteFileOpener(
    private val activity: SimpleActivity,
    private val getNotes: () -> List<Note>,
    private val createNote: (text: String, title: String, path: String, setChecklistAsDefault: Boolean) -> Unit,
    private val onFolderImported: () -> Unit
) {
    fun tryOpenFile() {
        activity.hideKeyboard()
        if (activity.hasPermission(PERMISSION_READ_STORAGE)) {
            openFile()
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"

                try {
                    val mimetypes = arrayOf("text/*", "application/json")
                    putExtra(Intent.EXTRA_MIME_TYPES, mimetypes)
                    activity.startActivityForResult(this, PICK_FILE_INTENT)
                } catch (e: ActivityNotFoundException) {
                    activity.toast(com.simplemobiletools.commons.R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    activity.showErrorToast(e)
                }
            }
        }
    }

    fun openFolder() {
        activity.handlePermission(PERMISSION_READ_STORAGE) { hasPermission ->
            if (hasPermission) {
                FilePickerDialog(activity, pickFile = false, canAddShowHiddenButton = true) { path ->
                    if (File(path).isDirectory) {
                        ImportFolderDialog(activity, path) {
                            onFolderImported()
                        }
                    }
                }
            } else {
                activity.toast(com.simplemobiletools.commons.R.string.no_storage_permissions)
            }
        }
    }

    fun importUri(uri: Uri) {
        when (uri.scheme) {
            "file" -> uri.path?.let(::openPath)
            "content" -> {
                val realPath = activity.getRealPathFromURI(uri)
                if (activity.hasPermission(PERMISSION_READ_STORAGE)) {
                    if (realPath != null) {
                        openPath(realPath)
                    } else {
                        activity.toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                    }
                } else if (realPath != null && realPath != "") {
                    checkFile(realPath, false) {
                        addNoteFromUri(uri, realPath.getFilenameFromPath())
                    }
                } else {
                    addNoteFromUri(uri)
                }
            }
        }
    }

    private fun openFile() {
        FilePickerDialog(activity, canAddShowHiddenButton = true) {
            checkFile(it, true) { file ->
                showOpenFileDialog(file)
            }
        }
    }

    // Files opened from other apps go through the same confirmation as "Open file", never silently added
    private fun openPath(path: String) {
        checkFile(path, false) {
            showOpenFileDialog(it)
        }
    }

    private fun checkFile(path: String, checkTitle: Boolean, onChecksPassed: (file: File) -> Unit) {
        val file = File(path)
        if (isAppPrivatePath(file)) {
            // binding a note to our own database or settings would let autosave overwrite them
            activity.toast(com.simplemobiletools.commons.R.string.system_folder_restriction)
        } else if (path.isMediaFile()) {
            activity.toast(com.simplemobiletools.commons.R.string.invalid_file_format)
        } else if (file.length() > MAX_NOTE_FILE_BYTES) {
            // a first, cheap check; the read itself is capped too, as this size can't be trusted for outside content
            activity.toast(R.string.file_too_large)
        } else if (checkTitle && isTitleTaken(path.getFilenameFromPath())) {
            activity.toast(R.string.title_taken)
        } else {
            onChecksPassed(file)
        }
    }

    private fun isTitleTaken(title: String) = getNotes().any { it.title.equals(title, true) }

    private fun isAppPrivatePath(file: File): Boolean {
        val target = try {
            file.canonicalPath
        } catch (e: Exception) {
            return true
        }

        val privateDirs = listOfNotNull(
            activity.applicationInfo.dataDir?.let(::File),
            activity.filesDir,
            activity.cacheDir,
            activity.noBackupFilesDir,
            activity.codeCacheDir,
            activity.getDatabasePath("notes.db").parentFile
        )

        return privateDirs.any { dir ->
            val dirPath = try {
                dir.canonicalPath
            } catch (e: Exception) {
                dir.absolutePath
            }
            target == dirPath || target.startsWith(dirPath + File.separator)
        }
    }

    // Reads the content off the main thread. The size a provider reports (available(), a _data path) can't be trusted,
    // so the read itself stops at the note size limit.
    private fun addNoteFromUri(uri: Uri, filename: String? = null) {
        ensureBackgroundThread {
            val content = try {
                activity.contentResolver.openInputStream(uri)?.use { it.readNoteText() }
            } catch (e: NoteFileTooLargeException) {
                activity.toast(R.string.file_too_large)
                return@ensureBackgroundThread
            } catch (e: Exception) {
                activity.showErrorToast(e)
                return@ensureBackgroundThread
            }

            if (content == null) {
                activity.toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                return@ensureBackgroundThread
            }

            val uriFilename = when {
                filename?.isEmpty() == false -> filename
                uri.toString().startsWith("content://") -> activity.getFilenameFromContentUri(uri)
                else -> null
            }

            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    showNoteFromUriDialog(uri, uriFilename ?: getNewNoteTitle(), content)
                }
            }
        }
    }

    private fun showNoteFromUriDialog(uri: Uri, noteTitle: String, content: String) {
        // if we got here by some other app invoking the file open intent, we have no permission for updating the original file itself
        // we can do it only after using "Export as file" or "Open file" from our app
        val canSyncNoteWithFile = if (activity.hasPermission(PERMISSION_WRITE_STORAGE)) {
            true
        } else {
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                activity.applicationContext.contentResolver.takePersistableUriPermission(uri, takeFlags)
                true
            } catch (e: Exception) {
                false
            }
        }

        if (!canSyncNoteWithFile) {
            createNote(content, noteTitle, "", false)
            return
        }

        val items = arrayListOf(
            RadioItem(IMPORT_FILE_SYNC, activity.getString(R.string.update_file_at_note)),
            RadioItem(IMPORT_FILE_NO_SYNC, activity.getString(R.string.only_import_file_content))
        )

        RadioGroupDialog(activity, items) {
            val syncFile = it as Int == IMPORT_FILE_SYNC
            createNote(content, noteTitle, if (syncFile) uri.toString() else "", false)
        }
    }

    // Reads the file off the main thread, capped at the note size limit, then asks how to open it
    private fun showOpenFileDialog(file: File) {
        ensureBackgroundThread {
            val fileText = try {
                file.readNoteText().trim()
            } catch (e: NoteFileTooLargeException) {
                activity.toast(R.string.file_too_large)
                return@ensureBackgroundThread
            } catch (e: Exception) {
                activity.showErrorToast(e)
                return@ensureBackgroundThread
            }

            val isChecklist = fileText.parseChecklistItems() != null
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    return@runOnUiThread
                }

                val title = file.path.getFilenameFromPath().let { name -> if (isChecklist) name.substringBeforeLast('.') else name }
                val uniqueTitle = if (isTitleTaken(title)) activity.getString(R.string.note_title_from_file, title) else title

                OpenFileDialog(activity, file.path) { note ->
                    if (isChecklist) {
                        // Checklists are imported as a copy, never linked: saving would write JSON into the file
                        createNote(fileText, uniqueTitle, "", true)
                    } else {
                        createNote(note.value, uniqueTitle, note.path, false)
                    }
                }
            }
        }
    }

    private fun getNewNoteTitle(): String {
        val base = activity.getString(R.string.text_note)
        var i = 1
        while (true) {
            val tryTitle = "$base $i"
            if (getNotes().none { it.title == tryTitle }) {
                return tryTitle
            }
            i++
        }
    }

    companion object {
        const val PICK_FILE_INTENT = 1

        private const val IMPORT_FILE_SYNC = 1
        private const val IMPORT_FILE_NO_SYNC = 2
    }
}
