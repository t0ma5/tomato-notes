package tomato.notes.adapters

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter
import com.simplemobiletools.commons.extensions.showErrorToast
import tomato.notes.fragments.ChecklistFragment
import tomato.notes.fragments.CounterFragment
import tomato.notes.fragments.NoteFragment
import tomato.notes.fragments.TextFragment
import tomato.notes.helpers.NOTE_ID
import tomato.notes.models.Note
import tomato.notes.models.NoteType

class NotesPagerAdapter(fm: FragmentManager, val notes: List<Note>, val activity: Activity) : FragmentStatePagerAdapter(fm) {
    private var fragments: HashMap<Int, NoteFragment> = LinkedHashMap()

    override fun getCount() = notes.size

    override fun getItem(position: Int): NoteFragment {
        val bundle = Bundle()
        val note = notes[position]
        val id = note.id
        if (id != null) {
            bundle.putLong(NOTE_ID, id)
        }

        if (fragments.containsKey(position)) {
            return fragments[position]!!
        }

        val fragment = when (note.type) {
            NoteType.TYPE_TEXT -> TextFragment()
            NoteType.TYPE_CHECKLIST -> ChecklistFragment()
            NoteType.TYPE_COUNTER -> CounterFragment()
        }
        fragment.arguments = bundle
        fragments[position] = fragment
        return fragment
    }

    override fun getPageTitle(position: Int) = notes[position].title

    // storedText is what the note's file or database value now holds, so the editor knows it has nothing unsaved
    fun updateCurrentNoteData(position: Int, path: String, value: String, storedText: String) {
        (fragments[position])?.apply {
            updateNotePath(path)
            updateNoteValue(value)
            (this as? TextFragment)?.onTextStored(storedText)
        }
    }

    // The text of a text note's editor, or null while the note's own text is not loaded into it
    fun getLoadedNoteText(position: Int) = (fragments[position] as? TextFragment)?.getTextIfLoaded()

    fun getFragment(position: Int) = fragments[position]

    fun textFragment(position: Int): TextFragment? = (fragments[position] as? TextFragment)

    fun getCurrentNotesView(position: Int) = (fragments[position] as? TextFragment)?.getNotesView()

    fun getCurrentNoteViewText(position: Int) = (fragments[position] as? TextFragment)?.getCurrentNoteViewText()

    fun appendText(position: Int, text: String) = (fragments[position] as? TextFragment)?.appendText(text)

    fun saveCurrentNote(position: Int, force: Boolean) = (fragments[position] as? TextFragment)?.saveText(force)

    fun focusEditText(position: Int) = (fragments[position] as? TextFragment)?.focusEditText()

    fun anyHasUnsavedChanges() = fragments.values.any { (it as? TextFragment)?.hasUnsavedChanges() == true }

    // Cheap variant for every keystroke, it doesn't read linked files
    fun anyHasUnsavedEdits() = fragments.values.any { (it as? TextFragment)?.hasUnsavedEdits() == true }

    fun saveAllFragmentTexts() = fragments.values.forEach { (it as? TextFragment)?.saveText(false) }

    fun getNoteChecklistRawItems(position: Int) = (fragments[position] as? ChecklistFragment)?.items

    fun getNoteChecklistItems(position: Int) = (fragments[position] as? ChecklistFragment)?.getChecklistItems()

    fun getNoteCounterRawItems(position: Int) = (fragments[position] as? CounterFragment)?.items

    fun getNoteCounterItems(position: Int) = (fragments[position] as? CounterFragment)?.getCounterItems()

    fun undo(position: Int) = getFragment(position)?.undo()

    fun redo(position: Int) = getFragment(position)?.redo()

    override fun finishUpdate(container: ViewGroup) {
        try {
            super.finishUpdate(container)
        } catch (e: Exception) {
            activity.showErrorToast(e)
        }
    }

    override fun destroyItem(container: ViewGroup, position: Int, `object`: Any) {
        super.destroyItem(container, position, `object`)
        fragments.remove(position)
    }

    override fun instantiateItem(container: ViewGroup, position: Int): Any {
        val fragment = super.instantiateItem(container, position) as NoteFragment
        fragments[position] = fragment
        return fragment
    }

    fun removeDoneCheckListItems(position: Int) {
        (fragments[position] as? ChecklistFragment)?.removeDoneItems()
    }

    fun uncheckAllCheckListItems(position: Int) {
        (fragments[position] as? ChecklistFragment)?.uncheckAllItems()
    }

    fun refreshChecklist(position: Int) {
        (fragments[position] as? ChecklistFragment)?.refreshItems()
    }

    fun getPosition(noteId: Long) = notes.indexOfFirst { it.id == noteId }
}
