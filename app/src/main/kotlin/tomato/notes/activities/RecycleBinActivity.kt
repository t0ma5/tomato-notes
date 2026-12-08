package tomato.notes.activities

import android.os.Bundle
import androidx.recyclerview.widget.LinearLayoutManager
import com.simplemobiletools.commons.dialogs.ConfirmationDialog
import com.simplemobiletools.commons.extensions.getProperTextColor
import com.simplemobiletools.commons.extensions.toast
import com.simplemobiletools.commons.extensions.updateTextColors
import com.simplemobiletools.commons.extensions.viewBinding
import com.simplemobiletools.commons.helpers.NavigationIcon
import com.simplemobiletools.commons.helpers.ensureBackgroundThread
import tomato.notes.R
import tomato.notes.adapters.RecycleBinAdapter
import tomato.notes.databinding.ActivityRecycleBinBinding
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.notebooksDB
import tomato.notes.extensions.unlockNotebookIfNeeded
import tomato.notes.helpers.NotebookUnlockSession
import tomato.notes.helpers.RecycleBinHelper
import tomato.notes.models.Notebook
import tomato.notes.models.RecycleBinItem

class RecycleBinActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityRecycleBinBinding::inflate)
    private var adapter: RecycleBinAdapter? = null

    // Set on the UI thread by refreshItems: the listed items, and every notebook (live or deleted) by id
    private var shownItems = emptyList<RecycleBinItem>()
    private var notebooksById = emptyMap<Long?, Notebook>()

    override fun onCreate(savedInstanceState: Bundle?) {
        isMaterialActivity = true
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        updateMaterialActivityViews(binding.recycleBinCoordinator, binding.recycleBinList, useTransparentNavigation = true, useTopSearchMenu = false)

        adapter = RecycleBinAdapter(emptyList(), restoreClick = { restoreItem(it) }, deleteClick = { deleteItem(it) })
        binding.recycleBinList.layoutManager = LinearLayoutManager(this)
        binding.recycleBinList.adapter = adapter

        binding.recycleBinToolbar.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.empty_recycle_bin -> {
                    emptyBin()
                    true
                }
                else -> false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        setupPrimaryToolbar(binding.recycleBinToolbar, NavigationIcon.Arrow)
        updateTextColors(binding.recycleBinCoordinator)
        binding.recycleBinEmpty.setTextColor(getProperTextColor())
        refreshItems()
    }

    private fun refreshItems() {
        ensureBackgroundThread {
            val notebooks = notebooksDB.getDeletedNotebooks()
            val notes = notesDB.getDeletedNotes()
            val liveNotebooks = notebooksDB.getNotebooks().associateBy { it.id }
            val deletedNotebooks = notebooks.associateBy { it.id }

            val items = mutableListOf<RecycleBinItem>()
            notebooks.forEach { notebook ->
                items.add(
                    RecycleBinItem(
                        notebook = notebook,
                        title = notebook.title,
                        subtitle = getString(R.string.deleted_notebook)
                    )
                )
            }
            notes.forEach { note ->
                val deletedNotebook = deletedNotebooks[note.notebookId]
                if (deletedNotebook != null && note.deletedTs == deletedNotebook.deletedTs) {
                    return@forEach
                }
                val notebook = liveNotebooks[note.notebookId] ?: deletedNotebook
                val notebookTitle = notebook?.title ?: getString(R.string.notebooks)
                // The title of a note in a locked notebook stays hidden until that notebook is unlocked
                val title = if (NotebookUnlockSession.canShow(notebook)) note.title else getString(R.string.widget_locked_note)
                items.add(
                    RecycleBinItem(
                        note = note,
                        title = title,
                        subtitle = getString(R.string.deleted_note_in_notebook, notebookTitle)
                    )
                )
            }

            runOnUiThread {
                shownItems = items
                notebooksById = deletedNotebooks + liveNotebooks
                adapter?.updateItems(items)
                binding.recycleBinEmpty.visibility = if (items.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
    }

    // The notebook whose lock guards the item: the notebook itself, or the one its note is in
    private fun lockingNotebook(item: RecycleBinItem) = item.notebook ?: notebooksById[item.note?.notebookId]

    // Restoring or deleting something from a locked notebook asks for its lock first, like deleting the notebook
    // does, even if it was unlocked earlier in this session
    private fun restoreItem(item: RecycleBinItem) {
        unlockNotebookIfNeeded(lockingNotebook(item), force = true) {
            val helper = RecycleBinHelper(this)
            if (item.notebook != null) {
                helper.restoreNotebook(item.notebook) { refreshItems() }
            } else if (item.note != null) {
                helper.restoreNote(item.note) { refreshItems() }
            }
        }
    }

    private fun deleteItem(item: RecycleBinItem) {
        unlockNotebookIfNeeded(lockingNotebook(item), force = true) {
            // the unlock reveals the titles of that notebook's notes
            refreshItems()
            ConfirmationDialog(this, "", R.string.delete_permanently_confirm, com.simplemobiletools.commons.R.string.delete, com.simplemobiletools.commons.R.string.cancel) {
                val helper = RecycleBinHelper(this)
                if (item.notebook != null) {
                    helper.permanentlyDeleteNotebook(item.notebook) { refreshItems() }
                } else if (item.note != null) {
                    helper.permanentlyDeleteNote(item.note) { refreshItems() }
                }
            }
        }
    }

    // Emptying the bin deletes the items of locked notebooks too, so each of those is unlocked first
    private fun emptyBin() {
        val lockedNotebooks = shownItems.mapNotNull { lockingNotebook(it) }.filter { it.isLocked() }.distinctBy { it.id }
        unlockNotebooks(lockedNotebooks) {
            refreshItems()
            ConfirmationDialog(this, "", R.string.empty_recycle_bin_confirm, com.simplemobiletools.commons.R.string.delete, com.simplemobiletools.commons.R.string.cancel) {
                RecycleBinHelper(this).emptyRecycleBin {
                    toast(R.string.recycle_bin_emptied)
                    refreshItems()
                }
            }
        }
    }

    // One prompt after another; cancelling any of them stops the chain, so the callback never runs
    private fun unlockNotebooks(notebooks: List<Notebook>, callback: () -> Unit) {
        val notebook = notebooks.firstOrNull()
        if (notebook == null) {
            callback()
            return
        }

        unlockNotebookIfNeeded(notebook, force = true) {
            unlockNotebooks(notebooks.drop(1), callback)
        }
    }
}
