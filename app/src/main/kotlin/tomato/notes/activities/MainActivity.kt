package tomato.notes.activities

import android.accounts.NetworkErrorException
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.method.ArrowKeyMovementMethod
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.MenuItem
import android.view.inputmethod.EditorInfo
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.viewpager.widget.ViewPager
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
import tomato.notes.extensions.*
import tomato.notes.fragments.TextFragment
import tomato.notes.fragments.noteIoExecutor
import tomato.notes.helpers.*
import tomato.notes.models.MAX_NOTE_FILE_BYTES
import tomato.notes.models.Note
import tomato.notes.models.NoteFileTooLargeException
import tomato.notes.models.NoteType
import tomato.notes.models.Notebook
import tomato.notes.models.readNoteText
import java.io.File
import java.util.*

class MainActivity : SimpleActivity() {
    private val EXPORT_FILE_SYNC = 1
    private val EXPORT_FILE_NO_SYNC = 2

    private val IMPORT_FILE_SYNC = 1
    private val IMPORT_FILE_NO_SYNC = 2

    private val PICK_OPEN_FILE_INTENT = 1
    private val PICK_EXPORT_FILE_INTENT = 2

    private lateinit var mCurrentNote: Note
    private var mNotes = listOf<Note>()
    private var mAdapter: NotesPagerAdapter? = null
    private var currentNotebookId: Long = 1L
    private var noteViewWithTextSelected: MyEditText? = null
    private var saveNoteButton: MenuItem? = null

    private var wasInit = false
    private var storedEnableLineWrap = true
    private var showSaveButton = false
    private var showUndoButton = false
    private var showRedoButton = false
    private var searchIndex = 0
    private var searchMatches = emptyList<Int>()
    private var isSearchActive = false

    private var pendingFirstNotePrompt = false

    // The notebook whose notes are shown, null until its lock (if any) was passed
    private var currentNotebook: Notebook? = null
    private var isNotebookShown = false
    private var isUnlockPromptShowing = false
    // onShown actions of showNotebook calls that arrived while an unlock prompt was already open
    private val pendingOnShown = mutableListOf<() -> Unit>()
    private var lastSelectedPage = 0
    private var pendingNotePicker = false
    private var useSharedAxisMotion = false

    // Enabled only while back must do something else than leaving (see updateBackCallback),
    // so the system can show the predictive back animation the rest of the time
    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            onBackRequested()
        }
    }

    private lateinit var searchQueryET: MyEditText
    private lateinit var searchPrevBtn: ImageView
    private lateinit var searchNextBtn: ImageView
    private lateinit var searchClearBtn: ImageView

    private val binding by viewBinding(ActivityMainBinding::inflate)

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

        searchQueryET = findViewById(com.simplemobiletools.commons.R.id.search_query)
        searchPrevBtn = findViewById(com.simplemobiletools.commons.R.id.search_previous)
        searchNextBtn = findViewById(com.simplemobiletools.commons.R.id.search_next)
        searchClearBtn = findViewById(com.simplemobiletools.commons.R.id.search_clear)

        currentNotebookId = intent.getLongExtra(NOTEBOOK_ID, config.currentNotebookId).takeIf { it > 0L }
            ?: config.currentNotebookId
        pendingFirstNotePrompt = intent.getBooleanExtra(OPEN_NEW_NOTE_DIALOG, false)

        // widgets send 0 when their note is gone, treat it like no note
        val noteToOpen = intent.getLongExtra(OPEN_NOTE_ID, -1L).takeIf { it > 0L } ?: -1L
        val hasNoIntent = intent.action.isNullOrEmpty() && noteToOpen == -1L
        val launchIntent = intent
        if (noteToOpen > 0L) {
            NotesHelper(this).getNoteWithId(noteToOpen) { note ->
                showNotebook(note?.notebookId ?: currentNotebookId, if (note != null) noteToOpen else null) {
                    checkIntents(launchIntent)
                }
            }
        } else {
            showNotebook(currentNotebookId, null) {
                checkIntents(launchIntent)
            }
        }
        binding.pagerTabStrip.drawFullUnderline = false
        val textSize = getPercentageFontSize()
        binding.pagerTabStrip.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize)
        binding.pagerTabStrip.layoutParams.height =
            (textSize + resources.getDimension(com.simplemobiletools.commons.R.dimen.medium_margin) * 2).toInt()
        (binding.pagerTabStrip.layoutParams as ViewPager.LayoutParams).isDecor = true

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

        setupSearchButtons()
    }

    override fun onResume() {
        super.onResume()
        setupPrimaryToolbar(binding.mainToolbar, if (isTaskRoot) NavigationIcon.None else NavigationIcon.Arrow)
        if (isNotebookShown) {
            if (!NotebookUnlockSession.canShow(currentNotebook)) {
                // the app went to the background since the notebook was unlocked
                relockCurrentNotebook()
            } else {
                if (storedEnableLineWrap != config.enableLineWrap) {
                    initViewPager()
                }

                // a count is enough to notice notes added or removed elsewhere, no need to load every note body
                val notebookId = currentNotebookId
                ensureBackgroundThread {
                    val noteCount = notesDB.getNoteCountInNotebook(notebookId)
                    runOnUiThread {
                        if (isNotebookShown && notebookId == currentNotebookId && mNotes.size != noteCount && !isFinishing && !isDestroyed) {
                            initViewPager()
                        }
                    }
                }
            }
        }
        updateSecureFlag()

        refreshMenuItems()
        binding.pagerTabStrip.apply {
            val textSize = getPercentageFontSize()
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize)
            layoutParams.height =
                (textSize + resources.getDimension(com.simplemobiletools.commons.R.dimen.medium_margin) * 2).toInt()
            setGravity(Gravity.CENTER_VERTICAL)
            setNonPrimaryAlpha(0.4f)
            setTextColor(getPrimaryTextColor())
            tabIndicatorColor = getProperPrimaryColor()
        }
        updateTextColors(binding.viewPager)
        updateEmptyStateColors()
        // the autosave setting may have changed in Settings
        updateBackCallback()

        binding.searchWrapper.root.setBackgroundColor(getProperStatusBarColor())
        val contrastColor = getProperPrimaryColor().getContrastColor()
        arrayListOf(searchPrevBtn, searchNextBtn, searchClearBtn).forEach {
            it.applyColorFilter(contrastColor)
        }

        updateTopBarColors(binding.mainToolbar, getProperPrimaryColor())
        binding.pagerTabStrip.beGone()
    }

    override fun onPause() {
        super.onPause()
        storeStateVariables()
    }

    private fun refreshMenuItems() {
        val multipleNotesExist = mNotes.size > 1
        val isCurrentItemChecklist = isCurrentItemChecklist()
        val isCurrentItemCounter = isCurrentItemCounter()

        binding.mainToolbar.menu.apply {
            findItem(R.id.undo).apply {
                isVisible = showUndoButton && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
                icon?.alpha = if (isEnabled) 255 else 127
            }

            findItem(R.id.redo).apply {
                isVisible = showRedoButton && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
                icon?.alpha = if (isEnabled) 255 else 127
            }

            findItem(R.id.rename_note).isVisible = mNotes.isNotEmpty()
            findItem(R.id.open_note).isVisible = multipleNotesExist
            findItem(R.id.delete_note).isVisible = mNotes.isNotEmpty()
            findItem(R.id.open_search).isVisible =
                !isCurrentItemChecklist && !isCurrentItemCounter && (getCurrentFragment() as? TextFragment)?.isMarkdownPreview() != true
            findItem(R.id.remove_done_items).isVisible = isCurrentItemChecklist && mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
            findItem(R.id.uncheck_all_items).isVisible = isCurrentItemChecklist && mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
            findItem(R.id.sort_checklist).isVisible = isCurrentItemChecklist && mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
            findItem(R.id.import_folder).isVisible = !isQPlus()
            findItem(R.id.lock_note).isVisible = mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && !mCurrentNote.isLocked())
            findItem(R.id.unlock_note).isVisible = mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && mCurrentNote.isLocked())
            findItem(R.id.make_read_only).isVisible = mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && !mCurrentNote.isReadOnly)
            findItem(R.id.allow_editing).isVisible = mNotes.isNotEmpty() && (::mCurrentNote.isInitialized && mCurrentNote.isReadOnly)

            findItem(R.id.markdown_preview).apply {
                val textFragment = getCurrentFragment() as? tomato.notes.fragments.TextFragment
                isVisible = mNotes.isNotEmpty() && ::mCurrentNote.isInitialized && mCurrentNote.type == NoteType.TYPE_TEXT
                title = if (textFragment?.isMarkdownPreview() == true) getString(R.string.edit_note) else getString(R.string.markdown_preview)
            }
            findItem(R.id.edit_tags).isVisible = mNotes.isNotEmpty() && ::mCurrentNote.isInitialized
            findItem(R.id.new_note).isVisible = true
            findItem(R.id.move_note).isVisible = mNotes.isNotEmpty()
            findItem(R.id.share).isVisible = mNotes.isNotEmpty()
            findItem(R.id.export_as_file).isVisible = mNotes.isNotEmpty()
            findItem(R.id.print).isVisible = mNotes.isNotEmpty()
            findItem(R.id.cab_create_shortcut).isVisible = mNotes.isNotEmpty()

            saveNoteButton = findItem(R.id.save_note)
            saveNoteButton!!.isVisible =
                !config.autosaveNotes && showSaveButton && (::mCurrentNote.isInitialized && mCurrentNote.type == NoteType.TYPE_TEXT && !mCurrentNote.isReadOnly)
        }

        binding.pagerTabStrip.beGone()
        if (isNotebookShown && mNotes.isEmpty()) {
            // mCurrentNote may still be the note that was just deleted
            currentNotebook?.title?.let { binding.mainToolbar.title = it }
        } else if (::mCurrentNote.isInitialized) {
            binding.mainToolbar.title = mCurrentNote.title
        }
    }

    private fun setupOptionsMenu() {
        binding.mainToolbar.setOnMenuItemClickListener { menuItem ->
            if (config.autosaveNotes && menuItem.itemId != R.id.undo && menuItem.itemId != R.id.redo) {
                saveCurrentNote(false)
            }

            val fragment = getCurrentFragment()
            when (menuItem.itemId) {
                R.id.open_search -> fragment?.handleUnlocking { openSearch() }
                R.id.open_note -> displayOpenNoteDialog()
                R.id.save_note -> fragment?.handleUnlocking { saveNote() }
                R.id.undo -> undo()
                R.id.redo -> redo()
                R.id.new_note -> displayNewNoteDialog()
                R.id.rename_note -> fragment?.handleUnlocking { displayRenameDialog() }
                R.id.markdown_preview -> fragment?.handleUnlocking { toggleMarkdownPreview() }
                R.id.edit_tags -> fragment?.handleUnlocking { displayTagsDialog() }
                R.id.share -> fragment?.handleUnlocking { shareText() }
                R.id.cab_create_shortcut -> createShortcut()
                R.id.lock_note -> lockNote()
                R.id.unlock_note -> unlockNote()
                R.id.make_read_only, R.id.allow_editing -> fragment?.handleUnlocking { toggleReadOnly() }
                R.id.open_file -> tryOpenFile()
                R.id.import_folder -> openFolder()
                R.id.export_as_file -> fragment?.handleUnlocking { tryExportAsFile() }
                R.id.print -> fragment?.handleUnlocking { printText() }
                R.id.move_note -> fragment?.handleUnlocking { moveNoteToNotebook() }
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
        if (isSearchActive) {
            closeSearch()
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

    // Call whenever the search opens or closes, the text changes or is saved, the page or notebook changes,
    // or the autosave setting may have changed
    fun updateBackCallback() {
        backPressedCallback.isEnabled = isSearchActive ||
            (isNotebookShown && !config.autosaveNotes && mAdapter?.anyHasUnsavedEdits() == true)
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
        // widgets send 0 when their note or notebook is gone, treat it like none
        val wantedNoteId = intent.getLongExtra(OPEN_NOTE_ID, -1L).takeIf { it > 0L } ?: -1L
        val wantedNotebookId = intent.getLongExtra(NOTEBOOK_ID, -1L)
        pendingFirstNotePrompt = intent.getBooleanExtra(OPEN_NEW_NOTE_DIALOG, false)
        if (wantedNoteId > 0L) {
            NotesHelper(this).getNoteWithId(wantedNoteId) { note ->
                if (note != null && (note.notebookId != currentNotebookId || !isNotebookShown)) {
                    showNotebook(note.notebookId, wantedNoteId) {
                        checkIntents(intent)
                    }
                } else if (isNotebookShown) {
                    binding.viewPager.currentItem = getWantedNoteIndex(if (note != null) wantedNoteId else null)
                    checkIntents(intent)
                } else {
                    showNotebook(currentNotebookId, null) {
                        checkIntents(intent)
                    }
                }
            }
        } else if (wantedNotebookId > 0L && (wantedNotebookId != currentNotebookId || !isNotebookShown)) {
            showNotebook(wantedNotebookId, null) {
                checkIntents(intent)
            }
        } else if (isNotebookShown) {
            binding.viewPager.currentItem = getWantedNoteIndex(null)
            checkIntents(intent)
        } else {
            showNotebook(currentNotebookId, null) {
                checkIntents(intent)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (requestCode == PICK_OPEN_FILE_INTENT && resultCode == RESULT_OK && resultData != null && resultData.data != null) {
            importUri(resultData.data!!)
        } else if (requestCode == PICK_EXPORT_FILE_INTENT && resultCode == Activity.RESULT_OK && resultData != null && resultData.data != null && mNotes.isNotEmpty()) {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            applicationContext.contentResolver.takePersistableUriPermission(resultData.data!!, takeFlags)
            showExportFilePickUpdateDialog(resultData.dataString!!, getCurrentNoteValue())
        }
    }

    private fun isCurrentItemChecklist() = if (::mCurrentNote.isInitialized) mCurrentNote.type == NoteType.TYPE_CHECKLIST else false

    private fun isCurrentItemCounter() = if (::mCurrentNote.isInitialized) mCurrentNote.type == NoteType.TYPE_COUNTER else false

    // NEW_TEXT_NOTE / NEW_CHECKLIST come from the static launcher shortcuts (res/xml/shortcuts.xml).
    // This runs from showNotebook's onShown, so the notebook lock was passed first.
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
                        val newTextNote = Note(
                            id = null,
                            notebookId = currentNotebookId,
                            title = getCurrentFormattedDateTime(),
                            value = "",
                            type = NoteType.TYPE_TEXT,
                            path = "",
                            protectionType = PROTECTION_NONE,
                            protectionHash = ""
                        )
                        addNewNote(newTextNote)
                    } else if (intent.getBooleanExtra(NEW_CHECKLIST, false)) {
                        val newChecklist = Note(
                            id = null,
                            notebookId = currentNotebookId,
                            title = getCurrentFormattedDateTime(),
                            value = "",
                            type = NoteType.TYPE_CHECKLIST,
                            path = "",
                            protectionType = PROTECTION_NONE,
                            protectionHash = ""
                        )
                        addNewNote(newChecklist)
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

    private fun storeStateVariables() {
        config.apply {
            storedEnableLineWrap = enableLineWrap
        }
    }

    private fun handleTextIntent(text: String) {
        NotesHelper(this).getNotesInNotebook(currentNotebookId) {
            if (!isNotebookShown || !NotebookUnlockSession.canShow(currentNotebook)) {
                return@getNotesInNotebook
            }

            // locked notes are offered only while unlocked on screen
            val notes = it.filter { note -> !note.isLocked() || isNoteContentShown(note.id) }

            if (notes.isEmpty()) {
                displayNewNoteDialog(value = text)
                return@getNotesInNotebook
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

            NotesHelper(this).getNotesInNotebook(currentNotebookId) {
                mNotes = it
                importUri(uri)
            }
        }
    }

    private fun initViewPager(wantedNoteId: Long? = null) {
        NotesHelper(this).getNotesInNotebook(currentNotebookId) { notes ->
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
                if (pendingFirstNotePrompt) {
                    pendingFirstNotePrompt = false
                    displayNewNoteDialog()
                }
                return@getNotesInNotebook
            }

            mCurrentNote = mNotes[0]
            mAdapter = NotesPagerAdapter(supportFragmentManager, mNotes, this)
            binding.viewPager.apply {
                adapter = mAdapter
                currentItem = getWantedNoteIndex(wantedNoteId)
                config.currentNoteId = mCurrentNote.id!!
                lastSelectedPage = currentItem
            }

            if (!config.showKeyboard || mCurrentNote.type == NoteType.TYPE_CHECKLIST || mCurrentNote.type == NoteType.TYPE_COUNTER || mCurrentNote.isReadOnly) {
                hideKeyboard()
            }
            applyReadOnlyStateToCurrentNote()
            refreshMenuItems()
            updateSecureFlag()
            updateEmptyState()
            updateBackCallback()
            pendingFirstNotePrompt = false
        }
    }

    // Shown over the blank pager while the shown notebook has no notes
    private fun updateEmptyState() {
        binding.mainEmptyState.beVisibleIf(isNotebookShown && mNotes.isEmpty())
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

    // Shows the notebook's notes only after its lock was passed. An unlock earlier in this session
    // (in-app navigation that just prompted) counts, so the user isn't asked twice.
    private fun showNotebook(notebookId: Long, wantedNoteId: Long?, onShown: (() -> Unit)? = null) {
        NotebooksHelper(this).getNotebookWithId(notebookId) { notebook ->
            if (isFinishing || isDestroyed) {
                return@getNotebookWithId
            }

            val show = {
                currentNotebookId = notebookId
                currentNotebook = notebook
                config.currentNotebookId = notebookId
                isNotebookShown = true
                binding.viewPager.beVisible()
                initViewPager(wantedNoteId)
                onShown?.invoke()
                val pending = pendingOnShown.toList()
                pendingOnShown.clear()
                pending.forEach { it() }
                if (pendingNotePicker) {
                    pendingNotePicker = false
                    displayOpenNoteDialog()
                }
            }

            if (NotebookUnlockSession.canShow(notebook)) {
                show()
            } else if (isUnlockPromptShowing) {
                onShown?.let { pendingOnShown.add(it) }
            } else {
                isUnlockPromptShowing = true
                unlockNotebookIfNeeded(notebook, onCancel = {
                    isUnlockPromptShowing = false
                    pendingOnShown.clear()
                    onNotebookUnlockCanceled()
                }) {
                    isUnlockPromptShowing = false
                    show()
                }
            }
        }
    }

    // Nothing of the notebook was shown yet (or it was hidden again), so there is nothing to stay on
    private fun onNotebookUnlockCanceled() {
        if (!isNotebookShown) {
            finish()
        }
    }

    // Hides the current notebook's notes and asks for its lock again
    private fun relockCurrentNotebook() {
        if (isUnlockPromptShowing) {
            return
        }

        if (config.autosaveNotes) {
            mAdapter?.saveAllFragmentTexts()
        }
        isNotebookShown = false
        if (isSearchActive) {
            closeSearch()
        }
        hideKeyboard()
        binding.viewPager.beInvisible()
        updateEmptyState()
        updateBackCallback()
        showNotebook(currentNotebookId, if (::mCurrentNote.isInitialized) mCurrentNote.id else null)
    }

    private fun isNoteContentShown(noteId: Long?): Boolean {
        val index = mNotes.indexOfFirst { it.id == noteId }
        return index != -1 && mAdapter?.getFragment(index)?.shouldShowLockedContent == true
    }

    // FLAG_SECURE while a locked notebook or an unlocked locked note is on screen
    fun updateSecureFlag() {
        val notebookLocked = isNotebookShown && currentNotebook?.isLocked() == true
        val lockedNoteShown = ::mCurrentNote.isInitialized && mCurrentNote.isLocked() &&
            getCurrentFragment()?.shouldShowLockedContent == true
        setSecureContent(notebookLocked || lockedNoteShown)
    }

    fun refreshChecklistNote(noteId: Long) {
        val index = mAdapter?.getPosition(noteId) ?: return
        if (index != -1) {
            mAdapter?.refreshChecklist(index)
        }
    }

    private fun setupSearchButtons() {
        searchQueryET.onTextChangeListener {
            searchTextChanged(it)
        }

        searchPrevBtn.setOnClickListener {
            goToPrevSearchResult()
        }

        searchNextBtn.setOnClickListener {
            goToNextSearchResult()
        }

        searchClearBtn.setOnClickListener {
            closeSearch()
        }

        binding.viewPager.onPageChangeListener {
            searchIndex = 0
            searchMatches = emptyList()

            // the highlights live on the page we just left
            mAdapter?.textFragment(lastSelectedPage)?.clearSearchHighlights()
            currentTextFragment?.clearSearchHighlights()
            lastSelectedPage = it

            closeSearch()
        }

        searchQueryET.setOnEditorActionListener(TextView.OnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchNextBtn.performClick()
                return@OnEditorActionListener true
            }

            false
        })
    }

    private fun searchTextChanged(text: String) {
        currentNotesView()?.let { noteView ->
            currentTextFragment?.removeTextWatcher()
            noteView.text!!.clearBackgroundSpans()

            // matches of an older query must not move the cursor once the query is cleared or too short
            searchMatches = emptyList()
            if (isSearchActive && text.isNotBlank() && text.length > 1) {
                searchMatches = noteView.value.searchMatches(text)
                noteView.highlightText(text, getProperPrimaryColor())
            }

            currentTextFragment?.setTextWatcher()

            if (searchMatches.isNotEmpty()) {
                noteView.requestFocus()
                noteView.safeSetSelection(searchMatches.getOrNull(searchIndex) ?: 0)
            }

            // not after closeSearch, it would move the focus back into the hidden search field
            if (isSearchActive) {
                searchQueryET.postDelayed({
                    if (isSearchActive) {
                        searchQueryET.requestFocus()
                    }
                }, 50)
            }
        }
    }

    private fun goToPrevSearchResult() {
        currentNotesView()?.let { noteView ->
            if (searchIndex > 0) {
                searchIndex--
            } else {
                searchIndex = searchMatches.lastIndex
            }

            selectSearchMatch(noteView)
        }
    }

    private fun goToNextSearchResult() {
        currentNotesView()?.let { noteView ->
            if (searchIndex < searchMatches.lastIndex) {
                searchIndex++
            } else {
                searchIndex = 0
            }

            selectSearchMatch(noteView)
        }
    }

    private fun getCurrentFragment() = mAdapter?.getFragment(binding.viewPager.currentItem)

    private val currentTextFragment: TextFragment? get() = mAdapter?.textFragment(binding.viewPager.currentItem)

    private fun selectSearchMatch(editText: MyEditText) {
        if (searchMatches.isNotEmpty()) {
            editText.requestFocus()
            editText.safeSetSelection(searchMatches.getOrNull(searchIndex) ?: 0)
        } else {
            hideKeyboard()
        }
    }

    private fun openSearch() {
        isSearchActive = true
        updateBackCallback()
        binding.searchWrapper.root.fadeIn()
        showKeyboard(searchQueryET)

        currentNotesView()?.let { noteView ->
            noteView.requestFocus()
            noteView.safeSetSelection(0)
        }

        searchQueryET.postDelayed({
            searchQueryET.requestFocus()
        }, 250)
    }

    // Also runs from the back callback (predictive back included) while the search bar is open
    private fun closeSearch() {
        isSearchActive = false
        updateBackCallback()
        // clearing the query also clears the highlights of the current note through searchTextChanged
        searchQueryET.text?.clear()
        searchIndex = 0
        searchMatches = emptyList()
        currentTextFragment?.clearSearchHighlights()
        binding.searchWrapper.root.fadeOut()
        hideKeyboard()
    }

    private fun getWantedNoteIndex(wantedNoteId: Long?): Int {
        intent.removeExtra(OPEN_NOTE_ID)
        val noteIdToOpen = if (wantedNoteId == null || wantedNoteId <= 0L) config.currentNoteId else wantedNoteId
        return getNoteIndexWithId(noteIdToOpen)
    }

    private fun currentNotesView() = if (binding.viewPager == null) {
        null
    } else {
        mAdapter?.getCurrentNotesView(binding.viewPager.currentItem)
    }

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
            NotesHelper(this).getNotesInNotebook(currentNotebookId) {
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
            notebookId = currentNotebookId,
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

    private fun tryOpenFile() {
        hideKeyboard()
        if (hasPermission(PERMISSION_READ_STORAGE)) {
            openFile()
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"

                try {
                    val mimetypes = arrayOf("text/*", "application/json")
                    putExtra(Intent.EXTRA_MIME_TYPES, mimetypes)
                    startActivityForResult(this, PICK_OPEN_FILE_INTENT)
                } catch (e: ActivityNotFoundException) {
                    toast(com.simplemobiletools.commons.R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }

    private fun openFile() {
        FilePickerDialog(this, canAddShowHiddenButton = true) {
            checkFile(it, true) { file ->
                showOpenFileDialog(file)
            }
        }
    }

    private fun checkFile(path: String, checkTitle: Boolean, onChecksPassed: (file: File) -> Unit) {
        val file = File(path)
        if (isAppPrivatePath(file)) {
            // binding a note to our own database or settings would let autosave overwrite them
            toast(com.simplemobiletools.commons.R.string.system_folder_restriction)
        } else if (path.isMediaFile()) {
            toast(com.simplemobiletools.commons.R.string.invalid_file_format)
        } else if (file.length() > MAX_NOTE_FILE_BYTES) {
            // a first, cheap check; the read itself is capped too, as this size can't be trusted for outside content
            toast(R.string.file_too_large)
        } else if (checkTitle && mNotes.any { it.title.equals(path.getFilenameFromPath(), true) }) {
            toast(R.string.title_taken)
        } else {
            onChecksPassed(file)
        }
    }

    private fun isAppPrivatePath(file: File): Boolean {
        val target = try {
            file.canonicalPath
        } catch (e: Exception) {
            return true
        }

        val privateDirs = listOfNotNull(
            applicationInfo.dataDir?.let(::File),
            filesDir,
            cacheDir,
            noBackupFilesDir,
            codeCacheDir,
            getDatabasePath("notes.db").parentFile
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

    private fun openFolder(path: String, onChecksPassed: (file: File) -> Unit) {
        val file = File(path)
        if (file.isDirectory) {
            onChecksPassed(file)
        }
    }

    private fun importUri(uri: Uri) {
        when (uri.scheme) {
            "file" -> uri.path?.let(::openPath)
            "content" -> {
                val realPath = getRealPathFromURI(uri)
                if (hasPermission(PERMISSION_READ_STORAGE)) {
                    if (realPath != null) {
                        openPath(realPath)
                    } else {
                        toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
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

    // Reads the content off the main thread. The size a provider reports (available(), a _data path) can't be trusted,
    // so the read itself stops at the note size limit.
    private fun addNoteFromUri(uri: Uri, filename: String? = null) {
        ensureBackgroundThread {
            val content = try {
                contentResolver.openInputStream(uri)?.use { it.readNoteText() }
            } catch (e: NoteFileTooLargeException) {
                toast(R.string.file_too_large)
                return@ensureBackgroundThread
            } catch (e: Exception) {
                showErrorToast(e)
                return@ensureBackgroundThread
            }

            if (content == null) {
                toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                return@ensureBackgroundThread
            }

            val uriFilename = when {
                filename?.isEmpty() == false -> filename
                uri.toString().startsWith("content://") -> getFilenameFromContentUri(uri)
                else -> null
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    showNoteFromUriDialog(uri, uriFilename ?: getNewNoteTitle(), content)
                }
            }
        }
    }

    private fun showNoteFromUriDialog(uri: Uri, noteTitle: String, content: String) {
        val checklistItems = content.parseChecklistItems()

        // if we got here by some other app invoking the file open intent, we have no permission for updating the original file itself
        // we can do it only after using "Export as file" or "Open file" from our app
        val canSyncNoteWithFile = if (hasPermission(PERMISSION_WRITE_STORAGE)) {
            true
        } else {
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                applicationContext.contentResolver.takePersistableUriPermission(uri, takeFlags)
                true
            } catch (e: Exception) {
                false
            }
        }

        val noteType = if (checklistItems != null) NoteType.TYPE_CHECKLIST else NoteType.TYPE_TEXT
        if (!canSyncNoteWithFile) {
            val note = Note(
                id = null,
                notebookId = currentNotebookId,
                title = noteTitle,
                value = content,
                type = noteType,
                path = "",
                protectionType = PROTECTION_NONE,
                protectionHash = ""
            )
            displayNewNoteDialog(note.value, title = noteTitle, "")
        } else {
            val items = arrayListOf(
                RadioItem(IMPORT_FILE_SYNC, getString(R.string.update_file_at_note)),
                RadioItem(IMPORT_FILE_NO_SYNC, getString(R.string.only_import_file_content))
            )

            RadioGroupDialog(this, items) {
                val syncFile = it as Int == IMPORT_FILE_SYNC
                val path = if (syncFile) uri.toString() else ""
                val note = Note(
                    id = null,
                    notebookId = currentNotebookId,
                    title = noteTitle,
                    value = content,
                    type = noteType,
                    path = "",
                    protectionType = PROTECTION_NONE,
                    protectionHash = ""
                )
                displayNewNoteDialog(note.value, title = noteTitle, path)
            }
        }
    }

    // Files opened from other apps go through the same confirmation as "Open file", never silently added
    private fun openPath(path: String) {
        checkFile(path, false) {
            showOpenFileDialog(it)
        }
    }

    // Reads the file off the main thread, capped at the note size limit, then asks how to open it
    private fun showOpenFileDialog(file: File) {
        ensureBackgroundThread {
            val fileText = try {
                file.readNoteText().trim()
            } catch (e: NoteFileTooLargeException) {
                toast(R.string.file_too_large)
                return@ensureBackgroundThread
            } catch (e: Exception) {
                showErrorToast(e)
                return@ensureBackgroundThread
            }

            val isChecklist = fileText.parseChecklistItems() != null
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                val title = file.path.getFilenameFromPath().let { name -> if (isChecklist) name.substringBeforeLast('.') else name }
                val uniqueTitle = if (mNotes.any { note -> note.title.equals(title, true) }) {
                    getString(R.string.note_title_from_file, title)
                } else {
                    title
                }

                OpenFileDialog(this, file.path) { note ->
                    if (isChecklist) {
                        // Checklists are imported as a copy, never linked: saving would write JSON into the file
                        displayNewNoteDialog(fileText, title = uniqueTitle, "", setChecklistAsDefault = true)
                    } else {
                        displayNewNoteDialog(note.value, title = uniqueTitle, note.path)
                    }
                }
            }
        }
    }

    private fun openFolder() {
        handlePermission(PERMISSION_READ_STORAGE) { hasPermission ->
            if (hasPermission) {
                FilePickerDialog(this, pickFile = false, canAddShowHiddenButton = true) {
                    openFolder(it) {
                        ImportFolderDialog(this, it.path) {
                            NotesHelper(this).getNotesInNotebook(currentNotebookId) {
                                mNotes = it
                                showSaveButton = false
                                initViewPager()
                            }
                        }
                    }
                }
            } else {
                toast(com.simplemobiletools.commons.R.string.no_storage_permissions)
            }
        }
    }

    private fun getNewNoteTitle(): String {
        val base = getString(R.string.text_note)
        var i = 1
        while (true) {
            val tryTitle = "$base $i"
            if (mNotes.none { it.title == tryTitle }) {
                return tryTitle
            }
            i++
        }
    }

    private fun tryExportAsFile() {
        hideKeyboard()
        if (hasPermission(PERMISSION_WRITE_STORAGE)) {
            exportAsFile()
        } else {
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "text/*"
                putExtra(Intent.EXTRA_TITLE, "${mCurrentNote.title.removeSuffix(".txt")}.txt")
                addCategory(Intent.CATEGORY_OPENABLE)

                try {
                    startActivityForResult(this, PICK_EXPORT_FILE_INTENT)
                } catch (e: ActivityNotFoundException) {
                    toast(com.simplemobiletools.commons.R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: NetworkErrorException) {
                    toast(getString(R.string.cannot_load_over_internet), Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }

    private fun exportAsFile() {
        ExportFileDialog(this, mCurrentNote) {
            val textToExport = if (mCurrentNote.type == NoteType.TYPE_TEXT) getCurrentNoteText() else getCurrentNoteValue()
            if (textToExport == null || textToExport.isEmpty()) {
                toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
            } else if (mCurrentNote.type == NoteType.TYPE_TEXT) {
                showExportFilePickUpdateDialog(it, textToExport)
            } else {
                tryExportNoteValueToFile(it, mCurrentNote.title, textToExport, true)
            }
        }
    }

    private fun showExportFilePickUpdateDialog(exportPath: String, textToExport: String) {
        val items = arrayListOf(
            RadioItem(EXPORT_FILE_SYNC, getString(R.string.update_file_at_note)),
            RadioItem(EXPORT_FILE_NO_SYNC, getString(R.string.only_export_file_content))
        )

        RadioGroupDialog(this, items) {
            val syncFile = it as Int == EXPORT_FILE_SYNC
            // the note may be swiped away or reloaded while the file is written in the background
            val note = mCurrentNote
            val noteId = note.id ?: return@RadioGroupDialog
            tryExportNoteValueToFile(exportPath, note.title, textToExport, true) { exportedSuccessfully ->
                if (exportedSuccessfully) {
                    // The text is stored for linked notes too: backups contain it, and the note still has it if the file goes away
                    val newPath = if (syncFile) exportPath else ""
                    NotesHelper(this).updateNote({
                        updatePath(noteId, newPath)
                        updateValue(noteId, textToExport)
                    }) {
                        note.path = newPath
                        note.value = textToExport
                        val position = mAdapter?.getPosition(noteId) ?: -1
                        if (position != -1) {
                            mAdapter?.updateCurrentNoteData(position, newPath, textToExport, textToExport)
                        }
                        updateBackCallback()
                    }
                }
            }
        }
    }

    fun tryExportNoteValueToFile(path: String, title: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)? = null) {
        if (path.startsWith("content://")) {
            exportNoteValueToUri(Uri.parse(path), title, content, showSuccessToasts, callback)
        } else {
            handlePermission(PERMISSION_WRITE_STORAGE) {
                if (it) {
                    exportNoteValueToFile(path, content, showSuccessToasts, callback)
                } else {
                    callback?.invoke(false)
                }
            }
        }
    }

    private fun exportNoteValueToFile(path: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)? = null) {
        val write = {
            writeNoteFile(path.getFilenameFromPath(), showSuccessToasts, callback) {
                writeTextToPath(path, content)
            }
        }

        // SD card and USB storage before Android 11 are written through a folder the user has to grant first
        if (needsStupidWritePermissions(path)) {
            handleSAFDialog(path) { granted ->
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
            toast(com.simplemobiletools.commons.R.string.name_taken)
            return false
        }

        if (!needsStupidWritePermissions(path)) {
            file.writeText(content)
            return true
        }

        val document = if (file.exists()) {
            getDocumentFile(path)
        } else {
            file.parent?.let { getDocumentFile(it) }?.createFile("", path.getFilenameFromPath())
        }

        if (document == null) {
            // no folder access was granted (or it was taken away), so say it instead of dropping the text silently
            toast(R.string.file_write_no_access, Toast.LENGTH_LONG)
            return false
        }

        contentResolver.openOutputStream(document.uri, "wt")!!.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
        }
        return true
    }

    private fun exportNoteValueToUri(uri: Uri, title: String, content: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)? = null) {
        writeNoteFile(title, showSuccessToasts, callback) {
            contentResolver.openOutputStream(uri, "rwt")!!.bufferedWriter().use { out ->
                out.write(content)
            }
            true
        }
    }

    // Runs the write on the editor's I/O thread, so the main thread never waits for storage (or a cloud provider)
    // and writes to the same file keep their order. The callback and the success toast come back on the main thread.
    private fun writeNoteFile(title: String, showSuccessToasts: Boolean, callback: ((success: Boolean) -> Unit)?, write: () -> Boolean) {
        noteIoExecutor.execute {
            val success = try {
                write()
            } catch (e: Exception) {
                showErrorToast(e)
                false
            }

            runOnUiThread {
                if (success && showSuccessToasts) {
                    noteExportedSuccessfully(title)
                }
                callback?.invoke(success)
            }
        }
    }

    private fun noteExportedSuccessfully(title: String) {
        val message = String.format(getString(R.string.note_exported_successfully), title)
        toast(message)
    }

    fun noteSavedSuccessfully(title: String) {
        if (config.displaySuccess) {
            val message = String.format(getString(R.string.note_saved_successfully), title)
            toast(message)
        }
    }

    private fun printText() {
        try {
            val webView = WebView(this)
            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    super.onReceivedError(view, request, error)
                    if (request.isForMainFrame) {
                        toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    createWebPrintJob(view)
                }
            }

            webView.loadData(getPrintableText().replace("#", "%23"), "text/plain", "UTF-8")
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }

    private fun createWebPrintJob(webView: WebView) {
        val jobName = mCurrentNote.title
        val printAdapter = webView.createPrintDocumentAdapter(jobName)

        (getSystemService(Context.PRINT_SERVICE) as? PrintManager)?.apply {
            try {
                print(jobName, printAdapter, PrintAttributes.Builder().build())
            } catch (e: IllegalStateException) {
                showErrorToast(e)
            }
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

    private fun getPrintableText(): String {
        return when (mCurrentNote.type) {
            NoteType.TYPE_TEXT -> getCurrentNoteText() ?: ""
            NoteType.TYPE_CHECKLIST -> {
                var printableText = ""
                getPagerAdapter().getNoteChecklistRawItems(binding.viewPager.currentItem)?.forEach {
                    printableText += "${it.title}\n\n"
                }
                printableText
            }

            NoteType.TYPE_COUNTER -> {
                var printableText = ""
                getPagerAdapter().getNoteCounterRawItems(binding.viewPager.currentItem)?.forEach {
                    printableText += "${it.title}: ${it.count}\n\n"
                }
                printableText
            }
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

    // Only clears the note's deleted mark, so its notebook, order, pin and lock stay as they were
    private fun undoDeleteNote(note: Note) {
        val noteId = note.id ?: return
        RecycleBinHelper(this).restoreNote(note) {
            if (isFinishing || isDestroyed || !isNotebookShown || note.notebookId != currentNotebookId) {
                return@restoreNote
            }
            config.currentNoteId = noteId
            initViewPager(noteId)
        }
    }

    // fileToDelete is the deleted note's linked file when the user chose to delete it too
    private fun refreshNotes(noteToShow: Note?, deletedNote: Note, fileToDelete: String?) {
        NotesHelper(this).getNotesInNotebook(currentNotebookId) {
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
        OpenNoteDialog(this, currentNotebookId) { noteId, newNote ->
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

    private fun shareText() {
        val text = when (mCurrentNote.type) {
            NoteType.TYPE_TEXT -> getCurrentNoteText()
            else -> getPrintableText()
        }
        if (text.isNullOrEmpty()) {
            toast(R.string.cannot_share_empty_text)
            return
        }

        val res = resources
        val shareTitle = res.getString(com.simplemobiletools.commons.R.string.share_via)
        Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_SUBJECT, mCurrentNote.title)
            putExtra(Intent.EXTRA_TEXT, text)
            type = "text/plain"
            startActivity(Intent.createChooser(this, shareTitle))
        }
    }

    @SuppressLint("NewApi")
    private fun createShortcut() {
        val manager = getSystemService(ShortcutManager::class.java)
        if (manager.isRequestPinShortcutSupported) {
            val note = mCurrentNote
            val drawable = resources.getDrawable(R.drawable.shortcut_note).mutate()
            val appIconColor = baseConfig.appIconColor
            (drawable as LayerDrawable).findDrawableByLayerId(R.id.shortcut_plus_background).applyColorFilter(appIconColor)

            val intent = Intent(this, SplashActivity::class.java)
            intent.action = Intent.ACTION_VIEW
            intent.putExtra(OPEN_NOTE_ID, note.id)
            intent.flags = intent.flags or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY

            val shortcut = ShortcutInfo.Builder(this, note.hashCode().toString())
                .setShortLabel(mCurrentNote.title)
                .setIcon(Icon.createWithBitmap(drawable.convertToBitmap()))
                .setIntent(intent)
                .build()

            manager.requestPinShortcut(shortcut, null)
        }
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
        (getCurrentFragment() as? tomato.notes.fragments.TextFragment)?.toggleMarkdownPreview()
        refreshMenuItems()
    }

    private fun displayTagsDialog() {
        if (!::mCurrentNote.isInitialized) {
            return
        }

        tomato.notes.dialogs.EditTagsDialog(this, mCurrentNote) { updated ->
            mCurrentNote.tags = updated.tags
            mNotes.firstOrNull { it.id == updated.id }?.tags = updated.tags
        }
    }

    // True while the notes of a locked notebook are on screen
    fun isShownNotebookLocked() = isNotebookShown && currentNotebook?.isLocked() == true

    // A page changed its note's linked file (stopped linking), keep the list entry in line
    fun notePathChanged(noteId: Long, path: String) {
        mNotes.firstOrNull { it.id == noteId }?.path = path
    }

    // hasUnsavedEdits is about the page that calls this; pages without a save button pass false
    fun currentNoteTextChanged(hasUnsavedEdits: Boolean, showUndo: Boolean, showRedo: Boolean) {
        if (!isSearchActive) {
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
                if (showSaveButton != saveNoteButton?.isVisible) {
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

    fun onMoveNoteRequested() {
        moveNoteToNotebook()
    }

    private fun moveNoteToNotebook() {
        NotebooksHelper(this).getNotebooks { notebooks ->
            val otherNotebooks = notebooks.filter { it.id != currentNotebookId }
            if (otherNotebooks.isEmpty()) {
                toast(R.string.no_other_notebooks)
                return@getNotebooks
            }

            val notebookNames = otherNotebooks.map { it.title }.toTypedArray()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.select_target_notebook)
                .setItems(notebookNames) { _, which ->
                    val targetNotebookId = otherNotebooks[which].id!!
                    val note = mCurrentNote
                    val noteId = note.id ?: return@setItems
                    NotesHelper(this).updateNote({ updateNotebook(noteId, targetNotebookId) }) {
                        note.notebookId = targetNotebookId
                        toast(R.string.note_moved_successfully)
                        initViewPager()
                    }
                }
                .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
                .show()
        }
    }
}
