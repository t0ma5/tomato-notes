package tomato.notes.fragments

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.simplemobiletools.commons.extensions.*
import tomato.notes.R
import tomato.notes.activities.MainActivity
import tomato.notes.activities.SimpleActivity
import tomato.notes.adapters.ChecklistAdapter
import tomato.notes.databinding.FragmentChecklistBinding
import tomato.notes.dialogs.MigrateChecklistItemsDialog
import tomato.notes.dialogs.NewChecklistItemDialog
import tomato.notes.dialogs.RenameChecklistItemDialog
import tomato.notes.extensions.config
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.updateWidgets
import tomato.notes.helpers.CHECKED_ITEMS_TITLE_ID
import tomato.notes.helpers.NOTE_ID
import tomato.notes.helpers.NotesHelper
import tomato.notes.interfaces.ChecklistItemsListener
import tomato.notes.models.ChecklistItem
import tomato.notes.models.SnapshotHistory
import java.io.File

class ChecklistFragment : NoteFragment(), ChecklistItemsListener {

    private var noteId = 0L
    private val itemsHistory = SnapshotHistory()
    private var applyingHistory = false

    // The stored text (or the linked file) could not be read as a checklist. Nothing is written while this is set,
    // so the data that is there stays as it is.
    private var loadFailed = false

    private lateinit var binding: FragmentChecklistBinding

    var items = mutableListOf<ChecklistItem>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.setFragmentResultListener(NewChecklistItemDialog.REQUEST, this) { _, bundle ->
            val titles = bundle.getStringArrayList(NewChecklistItemDialog.RESULT_TITLES) ?: return@setFragmentResultListener
            addChecklistItems(titles)
        }
        childFragmentManager.setFragmentResultListener(RenameChecklistItemDialog.REQUEST, this) { _, bundle ->
            val itemId = bundle.getInt(RenameChecklistItemDialog.RESULT_ITEM_ID)
            val title = bundle.getString(RenameChecklistItemDialog.RESULT_TITLE) ?: return@setFragmentResultListener
            applyRenamedChecklistItem(itemId, title)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        binding = FragmentChecklistBinding.inflate(inflater, container, false)
        noteId = requireArguments().getLong(NOTE_ID, 0L)
        setupFragmentColors()
        return binding.root
    }

    override fun onResume() {
        super.onResume()
        loadNoteById(noteId)
    }

    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)

        if (menuVisible) {
            activity?.hideKeyboard()
            notifyHistoryChanged()
        } else if (::binding.isInitialized) {
            (binding.checklistList.adapter as? ChecklistAdapter)?.finishActMode()
        }
    }

    // Reads and parses the note off the main thread, after any save that is still waiting
    private fun loadNoteById(noteId: Long) {
        val appContext = context?.applicationContext ?: return
        noteIoExecutor.execute {
            val storedNote = appContext.notesDB.getNoteWithId(noteId)?.takeUnless { it.isDeleted() }
            val storedValue = storedNote?.getNoteStoredValue(appContext)
            // Only the parse is guarded. An exception anywhere else must never be taken for old-format data.
            val parsedItems = try {
                val checklistItemType = object : TypeToken<List<ChecklistItem>>() {}.type
                val parsed: List<ChecklistItem?> = Gson().fromJson<ArrayList<ChecklistItem>>(storedValue ?: "", checklistItemType) ?: ArrayList(1)
                // checklist title can be null only because of the glitch in upgrade to 6.6.0, remove this check in the future
                parsed.filterNotNull().filter { it.title != null && !it.isSectionHeader() }.toMutableList()
            } catch (e: Exception) {
                null
            }

            Handler(Looper.getMainLooper()).post {
                if (storedNote == null || view == null || activity?.isDestroyed != false || isNoteDeleted) {
                    return@post
                }

                note = storedNote
                val hadFailed = loadFailed
                loadFailed = false
                when {
                    storedValue != null && parsedItems != null -> items = parsedItems
                    // Plain lines from before checklists were stored as JSON. Text that starts with "[" is JSON that
                    // could not be parsed; rewriting that as plain items would overwrite the user's data.
                    storedValue != null && !storedValue.trimStart().startsWith("[") -> migrateCheckListOnFailure(storedValue)
                    else -> {
                        loadFailed = true
                        items = ArrayList()
                        if (!hadFailed) {
                            activity?.toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                        }
                    }
                }
                setupFragment()
            }
        }
    }

    private fun migrateCheckListOnFailure(storedValue: String) {
        items = storedValue.split("\n").map { it.trim() }.filter { it.isNotBlank() }.mapIndexed { index, value ->
            ChecklistItem(
                id = index,
                title = value,
                isDone = false
            )
        }.toMutableList()

        saveNote()
    }

    private fun setupFragment() {
        if (activity == null || requireActivity().isFinishing) {
            return
        }

        setupFragmentColors()
        checkLockState()
        setupAdapter()
    }

    private fun setupFragmentColors() {
        val adjustedPrimaryColor = requireActivity().getProperPrimaryColor()
        binding.checklistFab.apply {
            setColors(
                requireActivity().getProperTextColor(),
                adjustedPrimaryColor,
                adjustedPrimaryColor.getContrastColor()
            )

            setOnClickListener {
                if (note?.isReadOnly == true) {
                    return@setOnClickListener
                }
                showNewItemDialog()
                (binding.checklistList.adapter as? ChecklistAdapter)?.finishActMode()
            }
        }

        binding.fragmentPlaceholder.setTextColor(requireActivity().getProperTextColor())
        binding.fragmentPlaceholder2.apply {
            setTextColor(adjustedPrimaryColor)
            underlineText()
            setOnClickListener {
                if (note?.isReadOnly == true) {
                    return@setOnClickListener
                }
                showNewItemDialog()
            }
        }
    }

    override fun checkLockState() {
        if (note == null) {
            return
        }

        binding.apply {
            val canEdit = (!note!!.isLocked() || shouldShowLockedContent) && !note!!.isReadOnly && !loadFailed
            checklistContentHolder.beVisibleIf(!note!!.isLocked() || shouldShowLockedContent)
            checklistFab.beVisibleIf(canEdit)
            setupLockedViews(this.toCommonBinding(), note!!)
        }
    }

    override fun updateReadOnlyState(isReadOnly: Boolean) {
        note?.isReadOnly = isReadOnly
        if (::binding.isInitialized) {
            checkLockState()
            setupAdapter()
        }
    }

    private fun showNewItemDialog() {
        NewChecklistItemDialog.newInstance(noteId).show(childFragmentManager, NewChecklistItemDialog.REQUEST)
    }

    private fun addChecklistItems(titles: ArrayList<String>) {
        var currentMaxId = items.maxByOrNull { item -> item.id }?.id ?: 0
        val newItems = ArrayList<ChecklistItem>()

        titles.forEach { title ->
            title.split("\n").map { it.trim() }.filter { it.isNotBlank() }.forEach { row ->
                newItems.add(ChecklistItem(currentMaxId + 1, System.currentTimeMillis(), row, false))
                currentMaxId++
            }
        }

        captureHistory()
        items = persistedItems()
        if (config?.addNewChecklistItemsTop == true) {
            items.addAll(0, newItems)
        } else {
            items.addAll(newItems)
        }

        saveNote()
        setupAdapter()
    }

    override fun renameChecklistItem(item: ChecklistItem) {
        RenameChecklistItemDialog.newInstance(item.id, item.title)
            .show(childFragmentManager, RenameChecklistItemDialog.REQUEST)
    }

    private fun applyRenamedChecklistItem(itemId: Int, newTitle: String) {
        val item = items.firstOrNull { it.id == itemId } ?: return
        captureHistory()
        item.title = newTitle
        saveChecklist()
        (binding.checklistList.adapter as? ChecklistAdapter)?.finishActMode()
        setupAdapter()
    }

    private fun setupAdapter() {
        updateUIVisibility()
        val ctx = context ?: return
        items = ChecklistItem.sorted(
            items = persistedItems(),
            sorting = ctx.config.getChecklistSorting(noteId),
            moveDoneToBottom = ctx.config.moveDoneChecklistItems
        )
        val displayedItems = displayedItems()
        ChecklistAdapter(
            activity = activity as SimpleActivity,
            items = displayedItems,
            listener = this,
            recyclerView = binding.checklistList,
            showIcons = note?.isReadOnly != true,
            noteId = noteId,
            readOnly = note?.isReadOnly == true
        ) { item ->
            val clickedNote = item as ChecklistItem
            if (clickedNote.isSectionHeader()) {
                val collapsed = ctx.config.getCheckedItemsCollapsed(noteId)
                ctx.config.saveCheckedItemsCollapsed(noteId, !collapsed)
                setupAdapter()
                return@ChecklistAdapter
            }
            if (note?.isReadOnly == true) {
                return@ChecklistAdapter
            }
            val shownRows = shownRows()
            captureHistory()
            clickedNote.isDone = !clickedNote.isDone

            // saveNote also refreshes the widgets, once the note is written
            saveNote()
            updateAdapterInPlace(shownRows)
        }.apply {
            binding.checklistList.adapter = this
        }
    }

    // What a row shows, kept from before a change so the adapter can be told exactly which rows changed or moved
    private data class ShownRow(val id: Int, val title: String, val isDone: Boolean)

    private fun shownRows() = (binding.checklistList.adapter as? ChecklistAdapter)?.items?.map { ShownRow(it.id, it.title, it.isDone) }

    // Gives the current items to the existing adapter: only the rows that changed are rebound and the list keeps its place,
    // instead of a new adapter rebinding everything
    private fun updateAdapterInPlace(oldRows: List<ShownRow>?) {
        val adapter = binding.checklistList.adapter as? ChecklistAdapter
        val ctx = context
        if (adapter == null || oldRows == null || ctx == null) {
            setupAdapter()
            return
        }

        items = ChecklistItem.sorted(
            items = persistedItems(),
            sorting = ctx.config.getChecklistSorting(noteId),
            moveDoneToBottom = ctx.config.moveDoneChecklistItems
        )
        val newItems = displayedItems()
        val newRows = newItems.map { ShownRow(it.id, it.title, it.isDone) }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldRows.size

            override fun getNewListSize() = newRows.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) = oldRows[oldItemPosition].id == newRows[newItemPosition].id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = oldRows[oldItemPosition] == newRows[newItemPosition]
        })
        adapter.items = newItems
        diff.dispatchUpdatesTo(adapter)
    }

    private fun persistedItems() = items.filter { !it.isSectionHeader() }.toMutableList()

    private fun displayedItems(): MutableList<ChecklistItem> {
        if (config?.moveDoneChecklistItems != true) {
            return items
        }

        val checkedItems = items.filter { it.isDone }
        if (checkedItems.isEmpty()) {
            return items
        }

        val displayed = items.filter { !it.isDone }.toMutableList()
        displayed.add(
            ChecklistItem(
                id = CHECKED_ITEMS_TITLE_ID,
                dateCreated = 0L,
                title = getString(R.string.checked_items_count, checkedItems.size),
                isDone = false
            )
        )
        if (config?.getCheckedItemsCollapsed(noteId) != true) {
            displayed.addAll(checkedItems)
        }
        return displayed
    }

    private fun saveNote(refreshIndex: Int = -1, callback: () -> Unit = {}) {
        val currentNote = note ?: return
        if (loadFailed || isNoteDeleted) {
            return
        }

        if (currentNote.path.isNotEmpty() && !currentNote.path.startsWith("content://") && !File(currentNote.path).exists()) {
            return
        }

        if (context == null || activity == null) {
            return
        }

        if (refreshIndex != -1) {
            binding.checklistList.post {
                binding.checklistList.adapter?.notifyItemChanged(refreshIndex)
            }
        }

        val appContext = requireContext().applicationContext
        val id = currentNote.id
        if (currentNote.path.isNotEmpty() || id == null) {
            // file exports must start on the main thread
            currentNote.value = getChecklistItems()
            saveNoteValue(currentNote, currentNote.value) {
                appContext.updateWidgets()
                if (activity?.isFinishing == false) {
                    callback()
                }
            }
            return
        }

        // The items are copied here and turned into JSON on the save thread, together with the DB write
        val itemsToSave = persistedItems().map { it.copy() }
        noteIoExecutor.execute {
            val value = Gson().toJson(itemsToSave)
            appContext.notesDB.updateValue(id, value)
            appContext.updateWidgets()
            Handler(Looper.getMainLooper()).post {
                note?.value = value
                val activity = activity
                if (activity != null && !activity.isFinishing) {
                    if (!activity.isDestroyed) {
                        (activity as? MainActivity)?.noteSavedSuccessfully(currentNote.title)
                    }
                    callback()
                }
            }
        }
    }

    fun removeDoneItems() {
        captureHistory()
        items = persistedItems().filter { !it.isDone }.toMutableList() as ArrayList<ChecklistItem>
        saveNote()
        setupAdapter()
    }

    fun uncheckAllItems() {
        captureHistory()
        persistedItems().forEach { it.isDone = false }
        saveNote()
        setupAdapter()
    }

    private fun updateUIVisibility() {
        val isEmpty = persistedItems().isEmpty()
        binding.apply {
            fragmentPlaceholder.beVisibleIf(isEmpty)
            fragmentPlaceholder2.beVisibleIf(isEmpty && note?.isReadOnly != true && !loadFailed)
            checklistList.beVisibleIf(!isEmpty)
        }
    }

    fun getChecklistItems() = Gson().toJson(persistedItems())

    override fun saveChecklist(callback: () -> Unit) {
        if (note?.isReadOnly == true) {
            return
        }
        syncFromDisplayed()
        saveNote(callback = callback)
    }

    override fun onItemsReordered(reorderedItems: List<ChecklistItem>) {
        if (note?.isReadOnly == true) {
            return
        }
        syncFromDisplayed(reorderedItems)
    }

    private fun syncFromDisplayed(displayed: List<ChecklistItem>? = (binding.checklistList.adapter as? ChecklistAdapter)?.items) {
        if (displayed == null) {
            items = persistedItems()
            return
        }
        val visible = displayed.filter { !it.isSectionHeader() }
        val visibleIds = visible.map { it.id }.toSet()
        val hidden = persistedItems().filter { it.id !in visibleIds }
        items = (visible + hidden).toMutableList()
    }

    override fun captureHistory() {
        if (applyingHistory) {
            return
        }
        itemsHistory.push(getChecklistItems())
        notifyHistoryChanged()
    }

    override fun undo() {
        val previous = itemsHistory.undo(getChecklistItems()) ?: return
        applySnapshot(previous)
    }

    override fun redo() {
        val next = itemsHistory.redo(getChecklistItems()) ?: return
        applySnapshot(next)
    }

    override fun isUndoAvailable() = itemsHistory.canUndo()

    override fun isRedoAvailable() = itemsHistory.canRedo()

    private fun applySnapshot(json: String) {
        val checklistItemType = object : TypeToken<List<ChecklistItem>>() {}.type
        // a corrupt snapshot is ignored rather than wiping the list
        val snapshot = try {
            Gson().fromJson<ArrayList<ChecklistItem>>(json, checklistItemType) ?: ArrayList(1)
        } catch (e: Exception) {
            return
        }
        applyingHistory = true
        items = snapshot
        items = persistedItems()
        setupAdapter()
        saveNote()
        applyingHistory = false
        notifyHistoryChanged()
    }

    override fun refreshItems() {
        if (!::binding.isInitialized) {
            return
        }
        loadNoteById(noteId)
        setupAdapter()
    }

    override fun migrateChecklistItems(itemIds: List<Int>) {
        val activity = activity as? SimpleActivity ?: return
        MigrateChecklistItemsDialog(activity, noteId) { targetNoteId ->
            performMigration(itemIds, targetNoteId)
        }
    }

    override fun moveEntireNote() {
        (activity as? MainActivity)?.let { mainActivity ->
            // Delegate to the main activity's move note to notebook functionality
            mainActivity.onMoveNoteRequested()
        }
    }

    private fun performMigration(itemIds: List<Int>, targetNoteId: Long) {
        val itemsToMigrate = persistedItems().filter { it.id in itemIds }
        val appContext = context?.applicationContext ?: return

        NotesHelper(appContext).getNoteWithId(targetNoteId) { targetNote ->
            val activity = activity ?: return@getNoteWithId
            if (targetNote == null || activity.isFinishing) {
                return@getNoteWithId
            }

            // Get target note's current checklist items
            val targetItems = try {
                val checklistItemType = object : TypeToken<List<ChecklistItem>>() {}.type
                Gson().fromJson<ArrayList<ChecklistItem>>(targetNote.getNoteStoredValue(activity), checklistItemType) ?: ArrayList(1)
            } catch (e: Exception) {
                ArrayList(1)
            }

            // Find max ID in target note to avoid conflicts
            val maxTargetId = targetItems.maxByOrNull { it.id }?.id ?: 0
            var newId = maxTargetId + 1

            // Add migrated items to target note with new IDs
            val migratedItems = itemsToMigrate.map {
                ChecklistItem(newId++, it.dateCreated, it.title, it.isDone)
            }
            targetItems.addAll(migratedItems)
            targetNote.value = Gson().toJson(targetItems)

            // Save target note, then make its page reload so a stale in-memory list can't overwrite the moved items
            saveNoteValue(targetNote, targetNote.value) {
                (this.activity as? MainActivity)?.refreshChecklistNote(targetNoteId)
            }

            // Remove items from current note
            captureHistory()
            items = persistedItems().filter { it.id !in itemIds }.toMutableList()
            saveNote()
            setupAdapter()
            appContext.updateWidgets()
            activity.toast(R.string.items_moved_successfully)
        }
    }

    private fun FragmentChecklistBinding.toCommonBinding(): CommonNoteBinding = this.let {
        object : CommonNoteBinding {
            override val root: View = it.root
            override val noteLockedLayout: View = it.noteLockedLayout
            override val noteLockedImage: ImageView = it.noteLockedImage
            override val noteLockedLabel: TextView = it.noteLockedLabel
            override val noteLockedShow: TextView = it.noteLockedShow
        }
    }
}
