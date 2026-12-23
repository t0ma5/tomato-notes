package tomato.notes.activities

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.method.ArrowKeyMovementMethod
import android.text.method.LinkMovementMethod
import android.view.ActionMode
import androidx.activity.OnBackPressedCallback
import androidx.core.view.MenuCompat
import androidx.core.view.ViewCompat
import com.simplemobiletools.commons.dialogs.*
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.*
import com.simplemobiletools.commons.models.FileDirItem
import com.simplemobiletools.commons.models.RadioItem
import com.simplemobiletools.commons.views.MyEditText
import tomato.notes.R
import tomato.notes.adapters.NotesPagerAdapter
import tomato.notes.databinding.ActivityMainBinding
import tomato.notes.dialogs.*
import tomato.notes.editor.NoteFileExporter
import tomato.notes.editor.NoteFileOpener
import tomato.notes.editor.NoteSearchBar
import tomato.notes.editor.copyNoteToClipboard
import tomato.notes.editor.createNoteShortcut
import tomato.notes.editor.printNote
import tomato.notes.editor.shareNote
import tomato.notes.editor.showItemsForNote
import tomato.notes.extensions.*
import tomato.notes.fragments.TextFragment
import tomato.notes.helpers.*
import tomato.notes.models.ChecklistItem
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.io.File

// The note editor: a pager with one page (NoteFragment) per note. Search, files, the menu's items and
// copy / share / print live in the editor package.
class MainActivity : SimpleActivity() {
    private lateinit var mCurrentNote: Note
    private var mNotes = listOf<Note>()
    private var mAdapter: NotesPagerAdapter? = null
    private var noteViewWithTextSelected: MyEditText? = null

    private var wasInit = false
    private var storedEnableLineWrap = true
    private var showSaveButton = false
    private var showUndoButton = false
    private var showRedoButton = false

    // True once the notes were loaded into the pager
    private var areNotesShown = false
    private var pendingNotePicker = false
    private var useSharedAxisMotion = false

    // Enabled only while back must do something else than leaving (see updateBackCallback),
    // so the system can show the predictive back animation the rest of the time
    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            onBackRequested()
        }
    }

    private val binding by viewBinding(ActivityMainBinding::inflate)

    private val searchBar by lazy {
        NoteSearchBar(this, binding, getAdapter = { mAdapter }, onActiveChanged = { updateBackCallback() })
    }

    private val fileOpener = NoteFileOpener(
        activity = this,
        getNotes = { mNotes },
        createNote = { text, title, path, setChecklistAsDefault -> displayNewNoteDialog(text, title, path, setChecklistAsDefault) },
        onFolderImported = { reloadNotesAfterImport() }
    )

    private val fileExporter = NoteFileExporter(
        activity = this,
        getNote = { mCurrentNote },
        getNoteValue = { getCurrentNoteValue() },
        onNoteExported = { noteId, path, text -> noteExported(noteId, path, text) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        isMaterialActivity = true
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        useSharedAxisMotion = setupSharedAxisTransitions()
        setupOptionsMenu()
        refreshMenuItems()

        updateMaterialActivityViews(binding.mainCoordinator, null, useTransparentNavigation = true, useTopSearchMenu = false)
        applyBottomInsetsAsPadding(binding.mainLinearLayout)
        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        // widgets send 0 when their note is gone, treat it like no note
        val noteToOpen = intent.getLongExtra(OPEN_NOTE_ID, -1L).takeIf { it > 0L } ?: -1L
        val hasNoIntent = intent.action.isNullOrEmpty() && noteToOpen == -1L

        // registered once, they read the current mNotes / mAdapter
        binding.viewPager.onPageChangeListener {
            val note = mNotes.getOrNull(it) ?: return@onPageChangeListener
            mCurrentNote = note
            config.currentNoteId = note.id!!
            // TalkBack announces the note that was swiped to
            ViewCompat.setAccessibilityPaneTitle(binding.viewPager, note.title)
            applyReadOnlyStateToCurrentNote()
            refreshMenuItems()
            updateSecureFlag()
            updateBackCallback()
        }

        binding.mainEmptyNewNote.setOnClickListener {
            displayNewNoteDialog()
        }

        storeStateVariables()
        if (config.showNotePicker && savedInstanceState == null && hasNoIntent) {
            pendingNotePicker = true
        }

        wasInit = true

        searchBar.setup()

        // Last, as everything above must be set up before the notes show
        val launchIntent = intent
        if (noteToOpen > 0L) {
            NotesHelper(this).getNoteWithId(noteToOpen) { note ->
                showNotes(if (note != null) noteToOpen else null) {
                    checkIntents(launchIntent)
                }
            }
        } else {
            showNotes(null) {
                checkIntents(launchIntent)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        setupPrimaryToolbar(binding.mainToolbar, if (isTaskRoot) NavigationIcon.None else NavigationIcon.Arrow)
        if (areNotesShown) {
            if (storedEnableLineWrap != config.enableLineWrap) {
                initViewPager()
            }

            // a count is enough to notice notes added or removed elsewhere, no need to load every note body
            ensureBackgroundThread {
                val noteCount = notesDB.getNoteCount()
                runOnUiThread {
                    if (mNotes.size != noteCount && !isFinishing && !isDestroyed) {
                        initViewPager()
                    }
                }
            }
        }
        updateSecureFlag()

        refreshMenuItems()
        updateTextColors(binding.viewPager)
        updateEmptyStateColors()
        // the autosave setting may have changed in Settings
        updateBackCallback()

        searchBar.updateColors()
        updateTopBarColors(binding.mainToolbar, getProperPrimaryColor())
    }

    override fun onPause() {
        super.onPause()
        storeStateVariables()
    }

    private fun refreshMenuItems() {
        binding.mainToolbar.menu.showItemsForNote(
            note = if (::mCurrentNote.isInitialized) mCurrentNote else null,
            noteCount = mNotes.size,
            isMarkdownPreview = currentTextFragment?.isMarkdownPreview() == true,
            canUndo = showUndoButton,
            canRedo = showRedoButton,
            canSave = !config.autosaveNotes && showSaveButton
        )

        if (areNotesShown && mNotes.isEmpty()) {
            // mCurrentNote may still be the note that was just deleted
            binding.mainToolbar.title = getString(R.string.app_launcher_name)
        } else if (::mCurrentNote.isInitialized) {
            binding.mainToolbar.title = mCurrentNote.title
        }
    }

    private fun setupOptionsMenu() {
        MenuCompat.setGroupDividerEnabled(binding.mainToolbar.menu, true)
        binding.mainToolbar.setOnMenuItemClickListener { menuItem ->
            if (config.autosaveNotes && menuItem.itemId != R.id.undo && menuItem.itemId != R.id.redo) {
                saveCurrentNote(false)
            }

            val fragment = getCurrentFragment()
            when (menuItem.itemId) {
                R.id.open_search -> fragment?.handleUnlocking { searchBar.open() }
                R.id.open_note -> displayOpenNoteDialog()
                R.id.save_note -> fragment?.handleUnlocking { saveNote() }
                R.id.undo -> undo()
                R.id.redo -> redo()
                R.id.new_note -> displayNewNoteDialog()
                R.id.rename_note -> fragment?.handleUnlocking { displayRenameDialog() }
                R.id.markdown_preview -> fragment?.handleUnlocking { toggleMarkdownPreview() }
                R.id.edit_tags -> fragment?.handleUnlocking { displayTagsDialog() }
                R.id.copy_note -> fragment?.handleUnlocking { copyNoteToClipboard(mCurrentNote, getTextToCopy()) }
                R.id.share -> fragment?.handleUnlocking { shareNote(mCurrentNote, getPrintableText()) }
                R.id.cab_create_shortcut -> createNoteShortcut(mCurrentNote)
                R.id.lock_note -> lockNote()
                R.id.unlock_note -> unlockNote()
                R.id.make_read_only, R.id.allow_editing -> fragment?.handleUnlocking { toggleReadOnly() }
                R.id.open_file -> fileOpener.tryOpenFile()
                R.id.import_folder -> fileOpener.openFolder()
                R.id.export_as_file -> fragment?.handleUnlocking { fileExporter.tryExportAsFile() }
                R.id.print -> fragment?.handleUnlocking { printNote(mCurrentNote, getPrintableText()) }
                R.id.delete_note -> fragment?.handleUnlocking { displayDeleteNotePrompt() }
                R.id.remove_done_items -> fragment?.handleUnlocking { removeDoneItems() }
                R.id.uncheck_all_items -> fragment?.handleUnlocking { uncheckAllItems() }
                R.id.sort_checklist -> fragment?.handleUnlocking { displaySortChecklistDialog() }
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }
    }

    // https://code.google.com/p/android/issues/detail?id=191430 quickfix
    override fun onActionModeStarted(mode: ActionMode?) {
        super.onActionModeStarted(mode)
        if (wasInit) {
            currentNotesView()?.apply {
                if (config.clickableLinks || movementMethod is LinkMovementMethod || movementMethod is MyMovementMethod) {
                    movementMethod = ArrowKeyMovementMethod.getInstance()
                    noteViewWithTextSelected = this
                }
            }
        }
    }

    override fun onActionModeFinished(mode: ActionMode?) {
        super.onActionModeFinished(mode)
        if (config.clickableLinks) {
            noteViewWithTextSelected?.movementMethod = MyMovementMethod.getInstance()
        }
    }

    // onBackPressed() isn't called with predictive back (targetSdk 36), so this runs from an OnBackPressedCallback.
    // It is only enabled while the search is open or unsaved text needs the save / discard question,
    // with autosave on TextFragment.onPause saves on the way out.
    private fun onBackRequested() {
        if (searchBar.isActive) {
            searchBar.close()
        } else if (!config.autosaveNotes && mAdapter?.anyHasUnsavedChanges() == true) {
            ConfirmationAdvancedDialog(
                this,
                "",
                R.string.unsaved_changes_warning,
                com.simplemobiletools.commons.R.string.save,
                com.simplemobiletools.commons.R.string.discard
            ) {
                if (it) {
                    mAdapter?.saveAllFragmentTexts()
                }
                performDefaultBack()
            }
        } else {
            // the callback was stale
            performDefaultBack()
        }
    }

    // Lets the system handle back (finish or move the task back), then re-arms our callback if still needed
    private fun performDefaultBack() {
        backPressedCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        updateBackCallback()
    }

    // Call whenever the search opens or closes, the text changes or is saved, the page changes,
    // or the autosave setting may have changed
    fun updateBackCallback() {
        backPressedCallback.isEnabled = searchBar.isActive ||
            (!config.autosaveNotes && mAdapter?.anyHasUnsavedEdits() == true)
    }

    override fun finish() {
        super.finish()
        if (useSharedAxisMotion) {
            overrideSharedAxisCloseMotion()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // reused from the notes lists (slides back to them) or from a widget (system transitions)
        useSharedAxisMotion = setupSharedAxisTransitions()
        // widgets send 0 when their note is gone, treat it like none
        val wantedNoteId = intent.getLongExtra(OPEN_NOTE_ID, -1L).takeIf { it > 0L } ?: -1L
        if (wantedNoteId > 0L) {
            NotesHelper(this).getNoteWithId(wantedNoteId) { note ->
                openNoteFromIntent(intent, if (note != null) wantedNoteId else null)
            }
        } else {
            openNoteFromIntent(intent, null)
        }
    }

    private fun openNoteFromIntent(intent: Intent, wantedNoteId: Long?) {
        if (areNotesShown) {
            binding.viewPager.currentItem = getWantedNoteIndex(wantedNoteId)
            checkIntents(intent)
        } else {
            showNotes(wantedNoteId) {
                checkIntents(intent)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        val uri = resultData?.data
        if (resultCode != RESULT_OK || uri == null) {
            return
        }

        if (requestCode == NoteFileOpener.PICK_FILE_INTENT) {
            fileOpener.importUri(uri)
        } else if (requestCode == NoteFileExporter.PICK_FILE_INTENT && mNotes.isNotEmpty()) {
            fileExporter.exportToPickedFile(uri)
        }
    }

    // NEW_TEXT_NOTE / NEW_CHECKLIST come from the static launcher shortcuts (res/xml/shortcuts.xml).
    private fun checkIntents(intent: Intent) {
        intent.apply {
            if (action == Intent.ACTION_SEND && type == MIME_TEXT_PLAIN) {
                getStringExtra(Intent.EXTRA_TEXT)?.let {
                    handleTextIntent(it)
                    intent.removeExtra(Intent.EXTRA_TEXT)
                }
            }

            if (action == Intent.ACTION_VIEW) {
                val realPath = intent.getStringExtra(REAL_FILE_PATH)
                val isFromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
                if (!isFromHistory) {
                    if (realPath != null && hasPermission(PERMISSION_READ_STORAGE)) {
                        val file = File(realPath)
                        handleUri(Uri.fromFile(file))
                    } else if (intent.getBooleanExtra(NEW_TEXT_NOTE, false)) {
                        addNewNote(createEmptyNote(NoteType.TYPE_TEXT))
                    } else if (intent.getBooleanExtra(NEW_CHECKLIST, false)) {
                        addNewNote(createEmptyNote(NoteType.TYPE_CHECKLIST))
                    } else {
                        data?.let(::handleUri)
                    }
                }
                intent.removeCategory(Intent.CATEGORY_DEFAULT)
                intent.action = null
                intent.removeExtra(NEW_CHECKLIST)
                intent.removeExtra(NEW_TEXT_NOTE)
            }
        }
    }

    private fun createEmptyNote(type: NoteType) = Note(
        id = null,
        title = getCurrentFormattedDateTime(),
        value = "",
        type = type,
        path = "",
        protectionType = PROTECTION_NONE,
        protectionHash = ""
    )

    private fun storeStateVariables() {
        config.apply {
            storedEnableLineWrap = enableLineWrap
        }
    }

    private fun handleTextIntent(text: String) {
        NotesHelper(this).getNotes {
            // locked notes are offered only while unlocked on screen
            val notes = it.filter { note -> !note.isLocked() || isNoteContentShown(note.id) }

            if (notes.isEmpty()) {
                displayNewNoteDialog(value = text)
                return@getNotes
            }

            val list = arrayListOf<RadioItem>().apply {
                add(RadioItem(0, getString(R.string.create_new_note)))
                notes.forEachIndexed { index, note ->
                    add(RadioItem(index + 1, note.title))
                }
            }

            RadioGroupDialog(this, list, -1, R.string.add_to_note) {
                if (it as Int == 0) {
                    displayNewNoteDialog(text)
                } else {
                    updateSelectedNote(notes[it - 1].id!!)
                    addTextToCurrentNote(if (mCurrentNote.value.isEmpty()) text else "\n$text")
                }
            }
        }
    }

    private fun handleUri(uri: Uri) {
        val path = uri.path ?: return
        NotesHelper(this).getNoteIdWithPath(path) {
            if (it != null && it > 0L) {
                updateSelectedNote(it)
                return@getNoteIdWithPath
            }

            NotesHelper(this).getNotes {
                mNotes = it
                fileOpener.importUri(uri)
            }
        }
    }

    private fun initViewPager(wantedNoteId: Long? = null) {
        NotesHelper(this).getNotes { notes ->
            if (isFinishing || isDestroyed) {
                return@getNotes
            }

            areNotesShown = true
            // A fingerprint lock is never removed here when no fingerprint can be read: the note stays locked,
            // and unlocking it offers the device's screen lock instead (see performNoteSecurityCheck)
            mNotes = notes
            if (mNotes.isEmpty()) {
                mAdapter = NotesPagerAdapter(supportFragmentManager, mNotes, this)
                binding.viewPager.adapter = mAdapter
                hideKeyboard()
                refreshMenuItems()
                updateSecureFlag()
                updateEmptyState()
                updateBackCallback()
                return@getNotes
            }

            mCurrentNote = mNotes[0]
            mAdapter = NotesPagerAdapter(supportFragmentManager, mNotes, this)
            binding.viewPager.apply {
                adapter = mAdapter
                currentItem = getWantedNoteIndex(wantedNoteId)
                config.currentNoteId = mCurrentNote.id!!
                searchBar.lastSelectedPage = currentItem
            }

            if (!config.showKeyboard || mCurrentNote.type == NoteType.TYPE_CHECKLIST || mCurrentNote.type == NoteType.TYPE_COUNTER || mCurrentNote.isReadOnly) {
                hideKeyboard()
            }
            applyReadOnlyStateToCurrentNote()
            refreshMenuItems()
            updateSecureFlag()
            updateEmptyState()
            updateBackCallback()
        }
    }

    // Shown over the blank pager while there are no notes
    private fun updateEmptyState() {
        binding.mainEmptyState.beVisibleIf(areNotesShown && mNotes.isEmpty())
    }

    private fun updateEmptyStateColors() {
        val textColor = getProperTextColor()
        val primaryColor = getProperPrimaryColor()
        val contrastColor = primaryColor.getContrastColor()
        binding.mainEmptyIcon.applyColorFilter(textColor)
        binding.mainEmptyLabel.setTextColor(textColor)
        binding.mainEmptyNewNote.apply {
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            iconTint = ColorStateList.valueOf(contrastColor)
            setTextColor(contrastColor)
        }
    }

    // Loads the notes into the pager; onShown handles what the launching intent asked for
    private fun showNotes(wantedNoteId: Long?, onShown: () -> Unit) {
        if (isFinishing || isDestroyed) {
            return
        }

        initViewPager(wantedNoteId)
        onShown()
        if (pendingNotePicker) {
            pendingNotePicker = false
            displayOpenNoteDialog()
        }
    }

    private fun isNoteContentShown(noteId: Long?): Boolean {
        val index = mNotes.indexOfFirst { it.id == noteId }
        return index != -1 && mAdapter?.getFragment(index)?.shouldShowLockedContent == true
    }

    // FLAG_SECURE while an unlocked locked note is on screen
    fun updateSecureFlag() {
        val lockedNoteShown = ::mCurrentNote.isInitialized && mCurrentNote.isLocked() &&
            getCurrentFragment()?.shouldShowLockedContent == true
        setSecureContent(lockedNoteShown)
    }

    fun refreshChecklistNote(noteId: Long) {
        val index = mAdapter?.getPosition(noteId) ?: return
        if (index != -1) {
            mAdapter?.refreshChecklist(index)
        }
    }

    private fun getCurrentFragment() = mAdapter?.getFragment(binding.viewPager.currentItem)

    private val currentTextFragment: TextFragment? get() = mAdapter?.textFragment(binding.viewPager.currentItem)

    private fun getWantedNoteIndex(wantedNoteId: Long?): Int {
        intent.removeExtra(OPEN_NOTE_ID)
        val noteIdToOpen = if (wantedNoteId == null || wantedNoteId <= 0L) config.currentNoteId else wantedNoteId
        return getNoteIndexWithId(noteIdToOpen)
    }

    private fun currentNotesView() = mAdapter?.getCurrentNotesView(binding.viewPager.currentItem)

    private fun displayRenameDialog() {
        // with autosave on, the text was saved by the menu click that led here; the dialog only writes the title
        RenameNoteDialog(this, mCurrentNote) {
            mCurrentNote = it
            initViewPager(mCurrentNote.id)
        }
    }

    private fun updateSelectedNote(id: Long) {
        config.currentNoteId = id
        if (mNotes.isEmpty()) {
            NotesHelper(this).getNotes {
                mNotes = it
                updateSelectedNote(id)
            }
        } else {
            val index = getNoteIndexWithId(id)
            binding.viewPager.currentItem = index
            mCurrentNote = mNotes[index]
            applyReadOnlyStateToCurrentNote()
        }
    }

    private fun displayNewNoteDialog(
        value: String = "",
        title: String? = null,
        path: String = "",
        setChecklistAsDefault: Boolean = false,
        cancelCallback: (() -> Unit)? = null
    ) {
        NewNoteDialog(
            activity = this,
            title = title,
            setChecklistAsDefault = setChecklistAsDefault,
            callback = { note ->
                note.value = value
                note.path = path
                addNewNote(note)
            },
            cancelCallback = cancelCallback
        )
    }

    private fun addNewNote(note: Note) {
        NotesHelper(this).insertOrUpdateNote(note) { newNoteId ->
            showSaveButton = false
            showUndoButton = false
            showRedoButton = false
            initViewPager(newNoteId)
            updateSelectedNote(newNoteId)
            binding.viewPager.onGlobalLayout {
                mAdapter?.focusEditText(getNoteIndexWithId(newNoteId))
            }
        }
    }

    private fun reloadNotesAfterImport() {
        NotesHelper(this).getNotes {
            mNotes = it
            showSaveButton = false
            initViewPager()
        }
    }

    // For notes linked to a file, their pages save through this
    fun tryExportNoteValueToFile(path: String, title: String, content: String, showSuccessToasts: Boolean) {
        fileExporter.writeToFile(path, title, content, showSuccessToasts)
    }

    private fun noteExported(noteId: Long, path: String, text: String) {
        val position = mAdapter?.getPosition(noteId) ?: -1
        if (position != -1) {
            mAdapter?.updateCurrentNoteData(position, path, text, text)
        }
        updateBackCallback()
    }

    fun noteSavedSuccessfully(title: String) {
        if (config.displaySuccess) {
            val message = String.format(getString(R.string.note_saved_successfully), title)
            toast(message)
        }
    }

    private fun getPagerAdapter() = binding.viewPager.adapter as NotesPagerAdapter

    private fun getCurrentNoteText() = getPagerAdapter().getCurrentNoteViewText(binding.viewPager.currentItem)

    private fun getCurrentNoteValue(): String {
        return when (mCurrentNote.type) {
            NoteType.TYPE_TEXT -> getCurrentNoteText() ?: ""
            NoteType.TYPE_CHECKLIST -> getPagerAdapter().getNoteChecklistItems(binding.viewPager.currentItem) ?: ""
            NoteType.TYPE_COUNTER -> getPagerAdapter().getNoteCounterItems(binding.viewPager.currentItem) ?: ""
        }
    }

    // For print and share: checklists and counters have an empty line between the items
    private fun getPrintableText(): String {
        val page = binding.viewPager.currentItem
        return when (mCurrentNote.type) {
            NoteType.TYPE_TEXT -> getCurrentNoteText() ?: ""
            NoteType.TYPE_CHECKLIST -> getPagerAdapter().getNoteChecklistRawItems(page)?.joinToString("") { "${it.title}\n\n" } ?: ""
            NoteType.TYPE_COUNTER -> getPagerAdapter().getNoteCounterRawItems(page)?.joinToString("") { "${it.title}: ${it.count}\n\n" } ?: ""
        }
    }

    // A text note as it is, a checklist or counter with one item per line in on-screen order
    private fun getTextToCopy(): String? {
        val page = binding.viewPager.currentItem
        return when (mCurrentNote.type) {
            NoteType.TYPE_TEXT -> getCurrentNoteText()
            NoteType.TYPE_CHECKLIST -> {
                val items = getPagerAdapter().getNoteChecklistRawItems(page)?.filter { !it.isSectionHeader() }.orEmpty()
                ChecklistItem.displayOrder(items, config.getChecklistSorting(mCurrentNote.id), config.moveDoneChecklistItems)
                    .joinToString("\n") { it.title }
            }

            NoteType.TYPE_COUNTER -> getPagerAdapter().getNoteCounterRawItems(page)?.joinToString("\n") { "${it.title}: ${it.count}" }
        }
    }

    private fun addTextToCurrentNote(text: String) {
        if (::mCurrentNote.isInitialized && mCurrentNote.isReadOnly) {
            toast(R.string.note_is_read_only)
            return
        }
        getPagerAdapter().appendText(binding.viewPager.currentItem, text)
    }

    private fun saveCurrentNote(force: Boolean) {
        getPagerAdapter().saveCurrentNote(binding.viewPager.currentItem, force)
        if (mCurrentNote.type == NoteType.TYPE_CHECKLIST) {
            mCurrentNote.value = getPagerAdapter().getNoteChecklistItems(binding.viewPager.currentItem) ?: ""
        } else if (mCurrentNote.type == NoteType.TYPE_COUNTER) {
            mCurrentNote.value = getPagerAdapter().getNoteCounterItems(binding.viewPager.currentItem) ?: ""
        } else {
            mCurrentNote.value = getCurrentNoteText() ?: mCurrentNote.value
        }
    }

    // With the Recycle bin on, a delete can be undone, so it happens at once and a snackbar offers Undo.
    // The dialog stays when the delete is permanent, and for file-linked notes, where it asks whether
    // the file itself goes too (a deleted file cannot be undone).
    private fun displayDeleteNotePrompt() {
        if (config.useRecycleBin && mCurrentNote.path.isEmpty()) {
            deleteNote(false, mCurrentNote, offerUndo = true)
            return
        }

        DeleteNoteDialog(this, mCurrentNote) {
            deleteNote(it, mCurrentNote, offerUndo = true)
        }
    }

    fun deleteNote(deleteFile: Boolean, note: Note, offerUndo: Boolean = false) {
        if (mNotes.isEmpty() || note != mCurrentNote) {
            return
        }

        if (!deleteFile) {
            doDeleteNote(mCurrentNote, deleteFile, offerUndo)
        } else {
            handleSAFDialog(mCurrentNote.path) { granted ->
                if (granted) {
                    doDeleteNote(mCurrentNote, deleteFile, offerUndo)
                }
            }
        }
    }

    private fun doDeleteNote(note: Note, deleteFile: Boolean, offerUndo: Boolean) {
        val currentNoteIndex = mNotes.indexOf(note)
        val noteToRefresh = when {
            mNotes.size <= 1 -> null
            currentNoteIndex > 0 -> mNotes[currentNoteIndex - 1]
            else -> mNotes.getOrNull(currentNoteIndex + 1)
        }

        // The page lives on until the pager is rebuilt and saves once more when it goes away. That save must not
        // reach the deleted note or write its file again. Unsaved text was saved by the menu click (autosave on).
        val loadedText = if (currentNoteIndex != -1) mAdapter?.getLoadedNoteText(currentNoteIndex) else null
        mAdapter?.getFragment(currentNoteIndex)?.isNoteDeleted = true

        val useRecycleBin = config.useRecycleBin
        val filePath = note.path
        val delete = {
            RecycleBinHelper(this).deleteNote(note) {
                if (useRecycleBin && offerUndo && !deleteFile) {
                    showUndoSnackbar(binding.mainCoordinator, getString(R.string.note_moved_to_recycle_bin)) {
                        undoDeleteNote(note)
                    }
                } else if (useRecycleBin) {
                    toast(R.string.moved_to_recycle_bin)
                }
                // a trashed note keeps its checklist sorting, so it comes back as it was
                if (!useRecycleBin) {
                    note.id?.let {
                        config.removeChecklistSorting(it)
                    }
                }
                refreshNotes(noteToRefresh, note, if (deleteFile) filePath else null)
            }
        }

        val noteId = note.id
        if (deleteFile && useRecycleBin && noteId != null) {
            // The file is about to go, so the trashed note is unlinked first and keeps its text itself.
            // Restored from the Recycle bin, it is a normal note instead of one pointing at a missing file.
            NotesHelper(this).updateNote({
                if (loadedText != null) {
                    updateValue(noteId, loadedText)
                }
                updatePath(noteId, "")
            }) {
                note.path = ""
                delete()
            }
        } else {
            delete()
        }
    }

    // Only clears the note's deleted mark, so its order, pin and lock stay as they were
    private fun undoDeleteNote(note: Note) {
        val noteId = note.id ?: return
        RecycleBinHelper(this).restoreNote(note) {
            if (isFinishing || isDestroyed) {
                return@restoreNote
            }
            config.currentNoteId = noteId
            initViewPager(noteId)
        }
    }

    // fileToDelete is the deleted note's linked file when the user chose to delete it too
    private fun refreshNotes(noteToShow: Note?, deletedNote: Note, fileToDelete: String?) {
        NotesHelper(this).getNotes {
            mNotes = it
            if (mNotes.isEmpty()) {
                initViewPager()
            } else {
                val noteId = noteToShow?.id ?: mNotes.first().id
                updateSelectedNote(noteId!!)
                if (config.widgetNoteId == deletedNote.id) {
                    config.widgetNoteId = mCurrentNote.id!!
                    updateWidgets()
                }

                initViewPager()
            }

            if (fileToDelete != null) {
                deleteFile(FileDirItem(fileToDelete, deletedNote.title)) {
                    if (!it) {
                        toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                    }
                }
            }

            if (it.size <= 1 && config.showNotePicker) {
                config.showNotePicker = false
            }
        }
    }

    private fun displayOpenNoteDialog() {
        OpenNoteDialog(this) { noteId, newNote ->
            if (newNote == null) {
                updateSelectedNote(noteId)
            } else {
                addNewNote(newNote)
            }
        }
    }

    private fun saveNote() {
        saveCurrentNote(true)
        showSaveButton = false
        refreshMenuItems()
    }

    private fun undo() {
        mAdapter?.undo(binding.viewPager.currentItem)
    }

    private fun redo() {
        mAdapter?.redo(binding.viewPager.currentItem)
    }

    private fun getNoteIndexWithId(id: Long): Int {
        for (i in 0 until mNotes.count()) {
            if (mNotes[i].id == id) {
                mCurrentNote = mNotes[i]
                return i
            }
        }
        return 0
    }

    private fun lockNote() {
        ConfirmationDialog(this, "", R.string.locking_warning, com.simplemobiletools.commons.R.string.ok, com.simplemobiletools.commons.R.string.cancel) {
            SecurityDialog(this, "", SHOW_ALL_TABS) { hash, type, success ->
                if (success) {
                    setNoteProtection(mCurrentNote, type, hash)
                }
            }
        }
    }

    private fun unlockNote() {
        val note = mCurrentNote
        performNoteSecurityCheck(note) {
            setNoteProtection(note, PROTECTION_NONE, "")
        }
    }

    // Writes only the lock columns, then brings the copies in memory (the list entry and the note's page) in line
    private fun setNoteProtection(note: Note, protectionType: Int, protectionHash: String) {
        val noteId = note.id ?: return
        NotesHelper(this).updateNote({ updateProtection(noteId, protectionType, protectionHash) }) {
            note.protectionType = protectionType
            note.protectionHash = protectionHash
            val position = mAdapter?.getPosition(noteId) ?: -1
            if (position != -1) {
                mAdapter?.getFragment(position)?.updateProtection(protectionType, protectionHash)
            }
            refreshMenuItems()
            updateSecureFlag()
            updateWidgets()
        }
    }

    fun refreshMarkdownMenu() {
        refreshMenuItems()
    }

    private fun toggleReadOnly() {
        if (!::mCurrentNote.isInitialized) {
            return
        }

        val note = mCurrentNote
        val noteId = note.id ?: return
        val isReadOnly = !note.isReadOnly
        NotesHelper(this).updateNote({ updateReadOnly(noteId, isReadOnly) }) {
            note.isReadOnly = isReadOnly
            mNotes.firstOrNull { it.id == noteId }?.isReadOnly = isReadOnly
            val position = mAdapter?.getPosition(noteId) ?: -1
            if (position != -1) {
                mAdapter?.getFragment(position)?.updateReadOnlyState(isReadOnly)
            }
            refreshMenuItems()
        }
    }

    private fun applyReadOnlyStateToCurrentNote() {
        if (!::mCurrentNote.isInitialized) {
            return
        }
        getCurrentFragment()?.updateReadOnlyState(mCurrentNote.isReadOnly)
    }

    private fun toggleMarkdownPreview() {
        currentTextFragment?.toggleMarkdownPreview()
        refreshMenuItems()
    }

    private fun displayTagsDialog() {
        if (!::mCurrentNote.isInitialized) {
            return
        }

        EditTagsDialog(this, mCurrentNote) { updated ->
            mCurrentNote.tags = updated.tags
            mNotes.firstOrNull { it.id == updated.id }?.tags = updated.tags
        }
    }

    // A page changed its note's linked file (stopped linking), keep the list entry in line
    fun notePathChanged(noteId: Long, path: String) {
        mNotes.firstOrNull { it.id == noteId }?.path = path
    }

    // hasUnsavedEdits is about the page that calls this; pages without a save button pass false
    fun currentNoteTextChanged(hasUnsavedEdits: Boolean, showUndo: Boolean, showRedo: Boolean) {
        if (!searchBar.isActive) {
            var shouldRecreateMenu = false
            if (showUndo != showUndoButton) {
                showUndoButton = showUndo
                shouldRecreateMenu = true
            }

            if (showRedo != showRedoButton) {
                showRedoButton = showRedo
                shouldRecreateMenu = true
            }

            if (!config.autosaveNotes) {
                showSaveButton = hasUnsavedEdits
                if (showSaveButton != binding.mainToolbar.menu.findItem(R.id.save_note).isVisible) {
                    shouldRecreateMenu = true
                }
            }

            if (shouldRecreateMenu) {
                refreshMenuItems()
            }
        }
        updateBackCallback()
    }

    private fun removeDoneItems() {
        getPagerAdapter().removeDoneCheckListItems(binding.viewPager.currentItem)
    }

    private fun uncheckAllItems() {
        getPagerAdapter().uncheckAllCheckListItems(binding.viewPager.currentItem)
    }

    private fun displaySortChecklistDialog() {
        SortChecklistDialog(this, mCurrentNote.id) {
            getPagerAdapter().refreshChecklist(binding.viewPager.currentItem)
            updateWidgets()
        }
    }
}
