package tomato.notes.fragments

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.UnderlineSpan
import android.text.util.Linkify
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.viewbinding.ViewBinding
import com.simplemobiletools.commons.dialogs.ConfirmationDialog
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.views.MyEditText
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.LinkResolver
import io.noties.markwon.LinkResolverDef
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import tomato.notes.R
import tomato.notes.activities.MainActivity
import tomato.notes.databinding.FragmentTextBinding
import tomato.notes.databinding.NoteViewHorizScrollableBinding
import tomato.notes.databinding.NoteViewStaticBinding
import tomato.notes.extensions.applyReadOnlyFilters
import tomato.notes.extensions.config
import tomato.notes.extensions.enforcePlainText
import tomato.notes.extensions.getPercentageFontSize
import tomato.notes.extensions.getPrimaryTextColor
import tomato.notes.extensions.notesDB
import tomato.notes.extensions.updateWidgets
import tomato.notes.helpers.MyMovementMethod
import tomato.notes.helpers.NOTE_ID
import tomato.notes.helpers.NotesHelper
import tomato.notes.models.Note
import tomato.notes.models.TextHistory
import tomato.notes.models.TextHistoryItem
import java.io.File

// text history handling taken from https://gist.github.com/zeleven/0cfa738c1e8b65b23ff7df1fc30c9f7e
class TextFragment : NoteFragment() {
    private val TEXT = "text"
    private val PREVIEWING = "previewing"

    private var textHistory = TextHistory()
    private var isUndoOrRedo = false
    private var isPreviewing = false

    // Unsaved text restored after recreation or process death, applied once the note is loaded
    private var restoredText: String? = null

    // Stored note value the editor was last synced with, null until the first load
    private var loadedText: String? = null

    // The note is linked to a file that can't be read right now. Nothing is saved while this is set.
    private var fileUnavailable = false

    // Text appended (share intent) before the note was loaded
    private var pendingAppend: String? = null
    private var noteId = 0L
    private var touchDownX = 0f
    private var moveXThreshold = 0      // make sure swiping across notes works well, do not swallow the gestures

    private lateinit var binding: FragmentTextBinding
    private lateinit var innerBinding: ViewBinding
    private lateinit var noteEditText: MyEditText
    // Created per view so it never holds on to a destroyed activity
    private var markwon: Markwon? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        binding = FragmentTextBinding.inflate(inflater, container, false)
        noteId = requireArguments().getLong(NOTE_ID, 0L)
        moveXThreshold = resources.getDimension(com.simplemobiletools.commons.R.dimen.activity_margin).toInt()
        markwon = null
        if (savedInstanceState != null) {
            if (savedInstanceState.containsKey(TEXT)) {
                restoredText = savedInstanceState.getString(TEXT)
            }
            isPreviewing = savedInstanceState.getBoolean(PREVIEWING, false)
        }

        innerBinding = if (config!!.enableLineWrap) {
            NoteViewStaticBinding.inflate(inflater, binding.notesRelativeLayout, true).apply {
                noteEditText = textNoteView
            }
        } else {
            NoteViewHorizScrollableBinding.inflate(inflater, binding.notesRelativeLayout, true).apply {
                noteEditText = textNoteView
            }
        }
        noteEditText.enforcePlainText()
        // unsaved text is kept by onSaveInstanceState below, so locked notes can be left out
        noteEditText.isSaveEnabled = false
        if (config!!.clickableLinks) {
            noteEditText.apply {
                // MyMovementMethod opens links on an exact tap. linksClickable must stay false: with
                // setTextIsSelectable(true) TextView would also open any link touching the cursor after every tap,
                // so a tap anywhere near the end of an email or URL opened it
                linksClickable = false
                autoLinkMask = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES
                movementMethod = MyMovementMethod.getInstance()
            }
        }

        if (innerBinding is NoteViewHorizScrollableBinding) {
            val casted = innerBinding as NoteViewHorizScrollableBinding
            casted.notesHorizontalScrollview.onGlobalLayout {
                casted.textNoteView.minWidth = casted.notesHorizontalScrollview.width
            }
        }

        return binding.root
    }

    override fun onResume() {
        super.onResume()
        loadNote()
    }

    // Reads the note, and its linked file if it has one, off the main thread
    private fun loadNote() {
        val appContext = (context ?: return).applicationContext
        val id = noteId
        noteIoExecutor.execute {
            val storedNote = appContext.notesDB.getNoteWithId(id)?.takeUnless { it.isDeleted() }
            val storedValue = storedNote?.getNoteStoredValue(appContext)
            Handler(Looper.getMainLooper()).post {
                if (storedNote != null && view != null && activity != null && !isNoteDeleted) {
                    note = storedNote
                    setupFragment(storedValue)
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // with autosave on, back leaves without asking, so this is where the text gets saved; no toast on every pause
        if (config!!.autosaveNotes) {
            saveText(false, showSuccess = false)
        }

        removeTextWatcher()
    }

    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        if (!menuVisible && noteId != 0L && config?.autosaveNotes == true) {
            saveText(false)
        }

        if (menuVisible && noteId != 0L) {
            (activity as? MainActivity)?.currentNoteTextChanged(hasUnsavedEdits(), isUndoAvailable(), isRedoAvailable())
        }
    }

    // FragmentStatePagerAdapter keeps the saved state of every page swiped past, so the full text of each note would
    // add up to more than a Bundle may hold. Only unsaved edits are kept; everything else is loaded from storage again.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val currentNote = note
        val text = when {
            currentNote == null -> restoredText
            // never keep a locked note's text in the saved state
            currentNote.isLocked() -> null
            restoredText != null -> restoredText
            ::noteEditText.isInitialized && hasUnsavedEdits() -> getCurrentNoteViewText()
            else -> null
        }
        if (text != null && text.length <= MAX_SAVED_STATE_CHARS) {
            outState.putString(TEXT, text)
        }
        outState.putBoolean(PREVIEWING, isPreviewing)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        markwon = null
        binding.notesCounter.removeCallbacks(wordCountRunnable)
    }

    // fileContents is null when the note is linked to a file that can't be read
    @SuppressLint("ClickableViewAccessibility")
    private fun setupFragment(fileContents: String?) {
        val config = config ?: return
        val currentNote = note ?: return
        fileUnavailable = fileContents == null
        if (fileContents == null) {
            // Never delete the note here: the file may only be unreachable for now (SD card removed, access revoked)
            setupFileUnavailableViews(currentNote)
            checkLockState()
            return
        }

        noteEditText.apply {
            typeface = if (config.monospacedFont) Typeface.MONOSPACE else Typeface.DEFAULT

            val adjustedPrimaryColor = context.getPrimaryTextColor()
            setColors(context.getProperTextColor(), adjustedPrimaryColor, context.getProperBackgroundColor())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, context.getPercentageFontSize())
            highlightColor = adjustedPrimaryColor.adjustAlpha(.4f)

            gravity = config.getTextGravity()

            // Keep text the user typed but did not save (autosave off, or restored after process death),
            // replace it only when the editor still shows what was loaded last time.
            val currentText = text.toString()
            val pendingText = restoredText
            restoredText = null
            val hasLocalEdits = loadedText != null && currentText != loadedText
            val wantedText = when {
                pendingText != null && !currentNote.isLocked() -> pendingText
                hasLocalEdits -> currentText
                else -> fileContents
            }
            loadedText = fileContents

            if (currentText != wantedText) {
                removeTextWatcher()
                setText(wantedText)
                // the history described the replaced text, it can't be applied to the new one
                textHistory = TextHistory()
                setTextWatcher()
                setSelection(if (config.placeCursorToEnd) text!!.length else 0)
                if (isMenuVisible) {
                    (activity as? MainActivity)?.currentNoteTextChanged(hasUnsavedEdits(), isUndoAvailable(), isRedoAvailable())
                }
            }

            pendingAppend?.let {
                pendingAppend = null
                append(it)
            }

            if (config.showKeyboard && isMenuVisible && !currentNote.isReadOnly && (!currentNote.isLocked() || shouldShowLockedContent)) {
                onGlobalLayout {
                    if (activity?.isDestroyed == false) {
                        requestFocus()
                        val inputManager = requireActivity().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        inputManager.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }

            // also sets the keyboard's incognito flag
            updateReadOnlyState(currentNote.isReadOnly)
        }

        noteEditText.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> touchDownX = event.x
                MotionEvent.ACTION_MOVE -> {
                    val diffX = Math.abs(event.x - touchDownX)
                    if (diffX > moveXThreshold) {
                        binding.root.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            false
        }

        if (config.showWordCount) {
            binding.notesCounter.setTextColor(requireContext().getProperTextColor())
        }

        checkLockState()
        setTextWatcher()
    }

    // Shown instead of the editor while the linked file can't be read. The note and the text stored for it stay as they are.
    private fun setupFileUnavailableViews(note: Note) {
        val context = requireContext()
        val shownPath = if (note.path.startsWith("content://")) note.path else context.humanizePath(note.path)
        val primaryColor = context.getPrimaryTextColor()
        binding.apply {
            noteFileUnavailableLabel.text = getString(R.string.linked_file_unavailable, shownPath)
            noteFileUnavailableLabel.setTextColor(context.getProperTextColor())
            noteFileUnavailableLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, context.getPercentageFontSize())
            noteFileRetry.setTextColor(primaryColor)
            noteFileRetry.setOnClickListener {
                loadNote()
            }
            noteFileStopLinking.setTextColor(primaryColor)
            noteFileStopLinking.setOnClickListener {
                confirmStopLinking()
            }
        }
    }

    private fun confirmStopLinking() {
        val activity = activity ?: return
        ConfirmationDialog(
            activity,
            "",
            R.string.stop_linking_confirmation,
            R.string.stop_linking,
            com.simplemobiletools.commons.R.string.cancel
        ) {
            stopLinking()
        }
    }

    // Turns the note into a normal one with the text the app has stored for it. The file itself is not touched.
    private fun stopLinking() {
        val currentNote = note ?: return
        val id = currentNote.id ?: return
        val appContext = (context ?: return).applicationContext
        NotesHelper(appContext).updateNote({ updatePath(id, "") }) {
            (activity as? MainActivity)?.notePathChanged(id, "")
            appContext.updateWidgets()
            // a reload may have replaced the copy in the meantime
            val shownNote = note
            if (shownNote != null && view != null && activity != null) {
                shownNote.path = ""
                setupFragment(shownNote.value)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupKeyboardListener()
    }

    private fun setupKeyboardListener() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            if (insets.isVisible(WindowInsetsCompat.Type.ime()) && ::noteEditText.isInitialized) {
                // wait for the activity to relayout with the keyboard padding before scrolling to the caret
                noteEditText.postDelayed({
                    if (view != null && noteEditText.hasFocus()) {
                        noteEditText.bringPointIntoView(noteEditText.selectionEnd)
                    }
                }, KEYBOARD_SCROLL_DELAY)
            }
            insets
        }
    }

    override fun updateReadOnlyState(isReadOnly: Boolean) {
        // this page's copy decides whether saveText writes, so it must follow the activity's toggle
        note?.isReadOnly = isReadOnly
        if (!::noteEditText.isInitialized) {
            return
        }

        removeTextWatcher()
        val selection = noteEditText.selectionEnd
        noteEditText.apply {
            // before inputType: setting that restarts the input, which is when the keyboard reads these options
            imeOptions = getWantedImeOptions(imeOptions)
            val baseInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            inputType = if (isReadOnly) {
                baseInputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            } else {
                baseInputType
            }
            showSoftInputOnFocus = !isReadOnly
            isCursorVisible = true
            isLongClickable = true
            setTextIsSelectable(true)
            applyReadOnlyFilters(isReadOnly)
            // TalkBack reads it as "Edit box" either way, the state tells that typing won't work
            ViewCompat.setStateDescription(this, if (isReadOnly) context.getString(R.string.a11y_read_only) else null)
            if (isReadOnly) {
                activity?.hideKeyboard(this)
            }
            val length = text?.length ?: 0
            if (length > 0) {
                setSelection(selection.coerceIn(0, length))
            }
        }
        setTextWatcher()
    }

    // A locked note, or any note in a locked notebook, never feeds the keyboard's learning, whatever the incognito setting says
    private fun getWantedImeOptions(currentOptions: Int): Int {
        val isProtected = note?.isLocked() == true || (activity as? MainActivity)?.isShownNotebookLocked() == true
        return if (config?.useIncognitoMode == true || isProtected) {
            currentOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        } else {
            currentOptions.removeBit(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        }
    }

    // For when the note gets locked or unlocked while it is open
    private fun updateKeyboardLearning() {
        val wantedOptions = getWantedImeOptions(noteEditText.imeOptions)
        if (wantedOptions != noteEditText.imeOptions) {
            noteEditText.imeOptions = wantedOptions
            val inputManager = noteEditText.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            inputManager?.restartInput(noteEditText)
        }
    }

    fun setTextWatcher() {
        noteEditText.apply {
            removeTextChangedListener(textWatcher)
            addTextChangedListener(textWatcher)
        }
    }

    fun removeTextWatcher() = noteEditText.removeTextChangedListener(textWatcher)

    // span changes don't reach the text watcher, so it can stay attached
    fun clearSearchHighlights() {
        if (::noteEditText.isInitialized) {
            noteEditText.text?.clearBackgroundSpans()
        }
    }

    override fun checkLockState() {
        if (note == null) {
            return
        }

        binding.apply {
            val unlocked = !note!!.isLocked() || shouldShowLockedContent
            notesCounter.beVisibleIf(unlocked && !fileUnavailable && config!!.showWordCount)
            notesScrollview.beVisibleIf(unlocked && !isPreviewing && !fileUnavailable)
            notesMarkdownScrollview.beVisibleIf(unlocked && isPreviewing && !fileUnavailable)
            noteFileUnavailableLayout.beVisibleIf(unlocked && fileUnavailable)
            setupLockedViews(this.toCommonBinding(), note!!)
        }

        if (::noteEditText.isInitialized) {
            updateKeyboardLearning()
            // the counter is only kept up to date while it shows
            if (binding.notesCounter.isVisible()) {
                setWordCounter(noteEditText.text)
            }
        }

        if (isPreviewing && !fileUnavailable) {
            renderMarkdownPreview()
        }
    }

    fun isMarkdownPreview() = isPreviewing

    fun toggleMarkdownPreview() {
        if (isPreviewing) {
            isPreviewing = false
        } else {
            saveText(false)
            activity?.hideKeyboard()
            isPreviewing = true
        }
        checkLockState()
        (activity as? MainActivity)?.refreshMarkdownMenu()
    }

    private fun renderMarkdownPreview() {
        val text = getCurrentNoteViewText() ?: ""
        binding.notesMarkdownPreview.setTextColor(requireContext().getProperTextColor())
        binding.notesMarkdownPreview.setTextSize(TypedValue.COMPLEX_UNIT_PX, requireContext().getPercentageFontSize())
        val markwon = markwon ?: createMarkwon(binding.notesMarkdownPreview.context).also { markwon = it }
        markwon.setMarkdown(binding.notesMarkdownPreview, text)
    }

    // Links in the preview open web pages and emails only: a shared or imported note could link to any app's custom scheme
    private fun createMarkwon(context: Context): Markwon {
        val defaultResolver = LinkResolverDef()
        val safeResolver = object : LinkResolver {
            override fun resolve(view: View, link: String) {
                // a link without a scheme is opened as https by the default resolver
                val scheme = Uri.parse(link).scheme?.lowercase()
                if (scheme.isNullOrEmpty() || scheme in ALLOWED_LINK_SCHEMES) {
                    defaultResolver.resolve(view, link)
                }
            }
        }

        return Markwon.builder(context)
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver(safeResolver)
                }
            })
            .build()
    }

    fun getNotesView() = noteEditText

    fun saveText(force: Boolean, showSuccess: Boolean = true) {
        val currentNote = note
        if (currentNote == null || !::noteEditText.isInitialized) {
            return
        }

        // Compared with the text last loaded or saved, the linked file is not read again here.
        // Nothing valid to write before the first load, while the file is unavailable, or once the note was deleted.
        val oldText = loadedText
        if (oldText == null || fileUnavailable || isNoteDeleted) {
            return
        }

        if (currentNote.path.isNotEmpty() && !currentNote.path.startsWith("content://") && !File(currentNote.path).exists()) {
            return
        }

        if (context == null || activity == null) {
            return
        }

        if (currentNote.isReadOnly) {
            return
        }

        val newText = getCurrentNoteViewText()
        if (newText != null && (newText != oldText || force)) {
            currentNote.value = newText
            loadedText = newText
            val appContext = requireContext().applicationContext
            saveNoteValue(currentNote, newText, showSuccess) {
                appContext.updateWidgets()
            }
            (activity as? MainActivity)?.updateBackCallback()
        }
    }

    fun hasUnsavedChanges() = hasUnsavedEdits()

    // Compares with the value last loaded or saved instead of reading a linked file again, and without copying the text
    fun hasUnsavedEdits() = note != null && ::noteEditText.isInitialized && loadedText != null && !fileUnavailable &&
        !TextUtils.equals(noteEditText.text, loadedText)

    // The activity stored this text itself (export to a file), so the editor has nothing unsaved against it
    fun onTextStored(text: String) {
        loadedText = text
    }

    // The editor's text, or null while the note's own text was not loaded into it
    fun getTextIfLoaded() = if (loadedText != null && !fileUnavailable) getCurrentNoteViewText() else null

    // Appends now when the note is loaded, otherwise once it is
    fun appendText(text: String) {
        if (note == null || !::noteEditText.isInitialized || loadedText == null) {
            pendingAppend = (pendingAppend ?: "") + text
        } else {
            noteEditText.append(text)
        }
    }

    fun focusEditText() {
        noteEditText.requestFocus()
    }

    fun getCurrentNoteViewText() = noteEditText.text?.toString()

    private val wordCountRunnable = Runnable {
        if (view != null && ::noteEditText.isInitialized && binding.notesCounter.isVisible()) {
            setWordCounter(noteEditText.text)
        }
    }

    // Typing restarts the wait, so a long note is counted once the user pauses instead of on every key
    private fun scheduleWordCount() {
        if (!binding.notesCounter.isVisible()) {
            return
        }

        binding.notesCounter.removeCallbacks(wordCountRunnable)
        binding.notesCounter.postDelayed(wordCountRunnable, WORD_COUNT_DELAY)
    }

    // Words are separated by spaces and line breaks, counted in place without copying the text
    private fun setWordCounter(text: CharSequence?) {
        var words = 0
        var isInWord = false
        if (text != null) {
            for (i in 0 until text.length) {
                val char = text[i]
                if (char == ' ' || char == '\n') {
                    isInWord = false
                } else if (!isInWord) {
                    isInWord = true
                    words++
                }
            }
        }

        binding.notesCounter.text = words.toString()
        binding.notesCounter.contentDescription = resources.getQuantityString(R.plurals.a11y_word_count, words, words)
    }

    override fun undo() {
        if (note?.isReadOnly == true) {
            return
        }
        val edit = textHistory.getPrevious() ?: return

        val text = noteEditText.editableText
        val start = edit.start
        val end = start + if (edit.after != null) edit.after.length else 0

        isUndoOrRedo = true
        try {
            text.replace(start, end, edit.before)
        } catch (e: Exception) {
            isUndoOrRedo = false
            activity?.showErrorToast(e)
            return
        }

        isUndoOrRedo = false

        for (span in text.getSpans(0, text.length, UnderlineSpan::class.java)) {
            text.removeSpan(span)
        }

        Selection.setSelection(
            text, if (edit.before == null) {
                start
            } else {
                start + edit.before.length
            }
        )
    }

    override fun redo() {
        if (note?.isReadOnly == true) {
            return
        }
        val edit = textHistory.getNext() ?: return

        val text = noteEditText.editableText
        val start = edit.start
        val end = start + if (edit.before != null) edit.before.length else 0

        isUndoOrRedo = true
        try {
            text.replace(start, end, edit.after)
        } catch (e: Exception) {
            isUndoOrRedo = false
            activity?.showErrorToast(e)
            return
        }
        isUndoOrRedo = false

        for (o in text.getSpans(0, text.length, UnderlineSpan::class.java)) {
            text.removeSpan(o)
        }

        Selection.setSelection(
            text, if (edit.after == null) {
                start
            } else {
                start + edit.after.length
            }
        )
    }

    override fun isUndoAvailable() = textHistory.position > 0

    override fun isRedoAvailable() = textHistory.position < textHistory.history.size

    private val KEYBOARD_SCROLL_DELAY = 100L
    private val WORD_COUNT_DELAY = 300L

    // Unsaved text longer than this is not put into the saved state (a Bundle holds about 1 MB for the whole activity)
    private val MAX_SAVED_STATE_CHARS = 200 * 1000

    private var textWatcher: TextWatcher = object : TextWatcher {
        private var beforeChange: CharSequence? = null
        private var afterChange: CharSequence? = null

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
            if (!isUndoOrRedo) {
                beforeChange = s.subSequence(start, start + count)
            }
        }

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            if (!isUndoOrRedo) {
                afterChange = s.subSequence(start, start + count)
                textHistory.add(TextHistoryItem(start, beforeChange!!, afterChange!!))
            }
        }

        override fun afterTextChanged(editable: Editable) {
            scheduleWordCount()
            (activity as? MainActivity)?.currentNoteTextChanged(hasUnsavedEdits(), isUndoAvailable(), isRedoAvailable())
        }
    }

    private fun FragmentTextBinding.toCommonBinding(): CommonNoteBinding = this.let {
        object : CommonNoteBinding {
            override val root: View = it.root
            override val noteLockedLayout: View = it.noteLockedLayout
            override val noteLockedImage: ImageView = it.noteLockedImage
            override val noteLockedLabel: TextView = it.noteLockedLabel
            override val noteLockedShow: TextView = it.noteLockedShow
        }
    }

    companion object {
        private val ALLOWED_LINK_SCHEMES = setOf("http", "https", "mailto")
    }
}
