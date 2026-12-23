package tomato.notes.editor

import android.view.Menu
import android.view.MenuItem
import com.simplemobiletools.commons.helpers.isQPlus
import tomato.notes.R
import tomato.notes.models.Note
import tomato.notes.models.NoteType

// Shows the items of res/menu/menu.xml that fit the open note. note is null until the notes are loaded,
// and can still be the last note right after it was deleted, so noteCount says whether there is one.
fun Menu.showItemsForNote(
    note: Note?,
    noteCount: Int,
    isMarkdownPreview: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    canSave: Boolean
) {
    fun show(itemId: Int, isVisible: Boolean) {
        findItem(itemId).isVisible = isVisible
    }

    val hasNote = noteCount > 0
    val isEditable = note != null && !note.isReadOnly
    val isEditableChecklist = hasNote && isEditable && note?.type == NoteType.TYPE_CHECKLIST
    val isSaveShown = canSave && isEditable && note?.type == NoteType.TYPE_TEXT

    show(R.id.undo, canUndo && isEditable)
    show(R.id.redo, canRedo && isEditable)
    show(R.id.save_note, isSaveShown)
    show(R.id.open_search, (note == null || note.type == NoteType.TYPE_TEXT) && !isMarkdownPreview)
    // at most 3 icons in the bar: search moves into the menu while Save is shown
    findItem(R.id.open_search).setShowAsAction(if (isSaveShown) MenuItem.SHOW_AS_ACTION_NEVER else MenuItem.SHOW_AS_ACTION_ALWAYS)

    arrayOf(R.id.copy_note, R.id.share, R.id.rename_note, R.id.export_as_file, R.id.print, R.id.cab_create_shortcut, R.id.delete_note).forEach {
        show(it, hasNote)
    }

    show(R.id.markdown_preview, hasNote && note?.type == NoteType.TYPE_TEXT)
    findItem(R.id.markdown_preview).setTitle(if (isMarkdownPreview) R.string.edit_note else R.string.markdown_preview)
    show(R.id.sort_checklist, isEditableChecklist)
    show(R.id.uncheck_all_items, isEditableChecklist)
    show(R.id.remove_done_items, isEditableChecklist)

    show(R.id.edit_tags, hasNote && note != null)
    show(R.id.make_read_only, hasNote && note?.isReadOnly == false)
    show(R.id.allow_editing, hasNote && note?.isReadOnly == true)
    show(R.id.lock_note, hasNote && note?.isLocked() == false)
    show(R.id.unlock_note, hasNote && note?.isLocked() == true)

    show(R.id.open_note, noteCount > 1)
    show(R.id.import_folder, !isQPlus())
}
