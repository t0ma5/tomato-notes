package tomato.notes.dialogs

import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import com.simplemobiletools.commons.activities.BaseSimpleActivity
import com.simplemobiletools.commons.extensions.beGone
import com.simplemobiletools.commons.extensions.beVisible
import com.simplemobiletools.commons.extensions.getAlertDialogBuilder
import com.simplemobiletools.commons.extensions.setupDialogStuff
import tomato.notes.R
import tomato.notes.adapters.MigrateNoteAdapter
import tomato.notes.databinding.DialogMigrateNoteBinding
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.Note
import tomato.notes.models.NoteType

class MigrateChecklistItemsDialog(
    val activity: BaseSimpleActivity,
    private val currentNoteId: Long,
    private val requireChecklist: Boolean = true,
    val callback: (targetNoteId: Long) -> Unit
) {
    private var dialog: AlertDialog? = null
    private var allNotes = mutableListOf<Note>()

    init {
        NotesHelper(activity).getNotes { allStoredNotes ->
            // Locked notes can't be picked as a target
            val notes = allStoredNotes.filter { !it.isLocked() && it.id != currentNoteId }
            allNotes = (if (requireChecklist) notes.filter { it.type == NoteType.TYPE_CHECKLIST } else notes).toMutableList()
            initDialog()
        }
    }

    private fun initDialog() {
        val binding = DialogMigrateNoteBinding.inflate(activity.layoutInflater)

        if (allNotes.isEmpty()) {
            binding.migrateNoteList.beGone()
        }

        binding.migrateNoteList.layoutManager = LinearLayoutManager(activity)
        binding.migrateNoteList.adapter = MigrateNoteAdapter(
            activity = activity,
            notes = allNotes,
            recyclerView = binding.migrateNoteList,
            itemClick = { note ->
                callback((note as Note).id!!)
                dialog?.dismiss()
            }
        )

        // Setup the "Create new note" button
        binding.createNewNoteButton.beVisible()
        binding.createNewNoteButton.setOnClickListener {
            dialog?.dismiss()
            showCreateNewNoteDialog()
        }

        activity.getAlertDialogBuilder()
            .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.select_target_note) { alertDialog ->
                    dialog = alertDialog
                }
            }
    }

    private fun showCreateNewNoteDialog() {
        NewNoteDialog(
            activity = activity,
            title = null,
            setChecklistAsDefault = requireChecklist,
            callback = { newNote ->
                NotesHelper(activity).insertOrUpdateNote(newNote) { newNoteId ->
                    callback(newNoteId)
                }
            }
        )
    }
}
