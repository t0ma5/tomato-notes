package tomato.notes.editor

import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.TextView
import com.simplemobiletools.commons.extensions.applyColorFilter
import com.simplemobiletools.commons.extensions.clearBackgroundSpans
import com.simplemobiletools.commons.extensions.fadeIn
import com.simplemobiletools.commons.extensions.fadeOut
import com.simplemobiletools.commons.extensions.getContrastColor
import com.simplemobiletools.commons.extensions.getProperPrimaryColor
import com.simplemobiletools.commons.extensions.getProperStatusBarColor
import com.simplemobiletools.commons.extensions.hideKeyboard
import com.simplemobiletools.commons.extensions.highlightText
import com.simplemobiletools.commons.extensions.onPageChangeListener
import com.simplemobiletools.commons.extensions.onTextChangeListener
import com.simplemobiletools.commons.extensions.searchMatches
import com.simplemobiletools.commons.extensions.showKeyboard
import com.simplemobiletools.commons.extensions.value
import com.simplemobiletools.commons.views.MyEditText
import tomato.notes.activities.SimpleActivity
import tomato.notes.adapters.NotesPagerAdapter
import tomato.notes.databinding.ActivityMainBinding
import tomato.notes.extensions.safeSetSelection

// Search inside the open text note: the bar under the toolbar, its matches and their highlights
class NoteSearchBar(
    private val activity: SimpleActivity,
    private val binding: ActivityMainBinding,
    private val getAdapter: () -> NotesPagerAdapter?,
    private val onActiveChanged: () -> Unit
) {
    var isActive = false
        private set

    // The page whose highlights are cleared when another one is shown
    var lastSelectedPage = 0

    private var matchIndex = 0
    private var matches = emptyList<Int>()

    private val queryField: MyEditText by lazy { activity.findViewById(com.simplemobiletools.commons.R.id.search_query) }
    private val previousButton: ImageView by lazy { activity.findViewById(com.simplemobiletools.commons.R.id.search_previous) }
    private val nextButton: ImageView by lazy { activity.findViewById(com.simplemobiletools.commons.R.id.search_next) }
    private val clearButton: ImageView by lazy { activity.findViewById(com.simplemobiletools.commons.R.id.search_clear) }

    private val currentTextFragment get() = getAdapter()?.textFragment(binding.viewPager.currentItem)
    private val currentNoteView get() = getAdapter()?.getCurrentNotesView(binding.viewPager.currentItem)

    fun setup() {
        queryField.onTextChangeListener { queryChanged(it) }
        previousButton.setOnClickListener { goToPreviousMatch() }
        nextButton.setOnClickListener { goToNextMatch() }
        clearButton.setOnClickListener { close() }

        binding.viewPager.onPageChangeListener {
            matchIndex = 0
            matches = emptyList()

            // the highlights live on the page we just left
            getAdapter()?.textFragment(lastSelectedPage)?.clearSearchHighlights()
            currentTextFragment?.clearSearchHighlights()
            lastSelectedPage = it

            close()
        }

        queryField.setOnEditorActionListener(TextView.OnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                nextButton.performClick()
                return@OnEditorActionListener true
            }

            false
        })
    }

    fun updateColors() {
        binding.searchWrapper.root.setBackgroundColor(activity.getProperStatusBarColor())
        val contrastColor = activity.getProperPrimaryColor().getContrastColor()
        arrayOf(previousButton, nextButton, clearButton).forEach {
            it.applyColorFilter(contrastColor)
        }
    }

    fun open() {
        isActive = true
        onActiveChanged()
        binding.searchWrapper.root.fadeIn()
        activity.showKeyboard(queryField)

        currentNoteView?.let { noteView ->
            noteView.requestFocus()
            noteView.safeSetSelection(0)
        }

        queryField.postDelayed({
            queryField.requestFocus()
        }, 250)
    }

    // Also runs from the back callback (predictive back included) while the search bar is open
    fun close() {
        isActive = false
        onActiveChanged()
        // clearing the query also clears the highlights of the current note through queryChanged
        queryField.text?.clear()
        matchIndex = 0
        matches = emptyList()
        currentTextFragment?.clearSearchHighlights()
        binding.searchWrapper.root.fadeOut()
        activity.hideKeyboard()
    }

    private fun queryChanged(text: String) {
        currentNoteView?.let { noteView ->
            currentTextFragment?.removeTextWatcher()
            noteView.text!!.clearBackgroundSpans()

            // matches of an older query must not move the cursor once the query is cleared or too short
            matches = emptyList()
            if (isActive && text.isNotBlank() && text.length > 1) {
                matches = noteView.value.searchMatches(text)
                noteView.highlightText(text, activity.getProperPrimaryColor())
            }

            currentTextFragment?.setTextWatcher()

            if (matches.isNotEmpty()) {
                noteView.requestFocus()
                noteView.safeSetSelection(matches.getOrNull(matchIndex) ?: 0)
            }

            // not after close, it would move the focus back into the hidden search field
            if (isActive) {
                queryField.postDelayed({
                    if (isActive) {
                        queryField.requestFocus()
                    }
                }, 50)
            }
        }
    }

    private fun goToPreviousMatch() {
        currentNoteView?.let { noteView ->
            matchIndex = if (matchIndex > 0) matchIndex - 1 else matches.lastIndex
            selectMatch(noteView)
        }
    }

    private fun goToNextMatch() {
        currentNoteView?.let { noteView ->
            matchIndex = if (matchIndex < matches.lastIndex) matchIndex + 1 else 0
            selectMatch(noteView)
        }
    }

    private fun selectMatch(noteView: MyEditText) {
        if (matches.isNotEmpty()) {
            noteView.requestFocus()
            noteView.safeSetSelection(matches.getOrNull(matchIndex) ?: 0)
        } else {
            activity.hideKeyboard()
        }
    }
}
