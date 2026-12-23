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
import tomato.notes.helpers.RecycleBinHelper
import tomato.notes.models.Note

class RecycleBinActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityRecycleBinBinding::inflate)
    private var adapter: RecycleBinAdapter? = null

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
            val notes = notesDB.getDeletedNotes()
            runOnUiThread {
                adapter?.updateItems(notes)
                binding.recycleBinEmpty.visibility = if (notes.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
    }

    private fun restoreItem(note: Note) {
        RecycleBinHelper(this).restoreNote(note) { refreshItems() }
    }

    private fun deleteItem(note: Note) {
        ConfirmationDialog(this, "", R.string.delete_permanently_confirm, com.simplemobiletools.commons.R.string.delete, com.simplemobiletools.commons.R.string.cancel) {
            RecycleBinHelper(this).permanentlyDeleteNote(note) { refreshItems() }
        }
    }

    private fun emptyBin() {
        ConfirmationDialog(this, "", R.string.empty_recycle_bin_confirm, com.simplemobiletools.commons.R.string.delete, com.simplemobiletools.commons.R.string.cancel) {
            RecycleBinHelper(this).emptyRecycleBin {
                toast(R.string.recycle_bin_emptied)
                refreshItems()
            }
        }
    }
}
