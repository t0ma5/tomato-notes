package tomato.notes.interfaces

import androidx.room.*
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import tomato.notes.models.NoteTypeConverter

@Dao
@TypeConverters(NoteTypeConverter::class)
interface NotesDao {
    @Query("SELECT * FROM notes WHERE deleted_ts = 0 ORDER BY sort_order ASC, title COLLATE UNICODE ASC")
    fun getNotes(): List<Note>

    @Query("SELECT * FROM notes WHERE notebook_id = :notebookId AND deleted_ts = 0 ORDER BY sort_order ASC, title COLLATE UNICODE ASC")
    fun getNotesInNotebook(notebookId: Long): List<Note>

    @Query("SELECT COUNT(*) FROM notes WHERE notebook_id = :notebookId AND deleted_ts = 0")
    fun getNoteCountInNotebook(notebookId: Long): Int

    @Query("SELECT MAX(sort_order) FROM notes WHERE deleted_ts = 0")
    fun getMaxSortOrder(): Int?

    @Query("SELECT * FROM notes WHERE deleted_ts > 0 ORDER BY deleted_ts DESC")
    fun getDeletedNotes(): List<Note>

    @Query("SELECT * FROM notes WHERE id = :id")
    fun getNoteWithId(id: Long): Note?

    @Query("SELECT id FROM notes WHERE path = :path AND deleted_ts = 0")
    fun getNoteIdWithPath(path: String): Long?

    @Query("SELECT id FROM notes WHERE title = :title COLLATE NOCASE AND deleted_ts = 0")
    fun getNoteIdWithTitle(title: String): Long?

    @Query("SELECT id FROM notes WHERE notebook_id = :notebookId AND title = :title COLLATE NOCASE AND deleted_ts = 0")
    fun getNoteIdWithTitleInNotebook(title: String, notebookId: Long): Long?

    @Query("SELECT id FROM notes WHERE title = :title AND deleted_ts = 0")
    fun getNoteIdWithTitleCaseSensitive(title: String): Long?

    @Query("SELECT id FROM notes WHERE notebook_id = :notebookId AND title = :title AND deleted_ts = 0")
    fun getNoteIdWithTitleCaseSensitiveInNotebook(title: String, notebookId: Long): Long?

    @Query("UPDATE notes SET notebook_id = :targetNotebookId WHERE notebook_id = :sourceNotebookId")
    fun moveNotesToNotebook(sourceNotebookId: Long, targetNotebookId: Long)

    @Query("UPDATE notes SET pinned = :pinned WHERE id = :id")
    fun updatePinned(id: Long, pinned: Int)

    @Query("UPDATE notes SET sort_order = :sortOrder WHERE id = :id")
    fun updateSortOrder(id: Long, sortOrder: Int)

    @Query("UPDATE notes SET deleted_ts = :deletedTs WHERE id = :id")
    fun updateDeletedTs(id: Long, deletedTs: Long)

    @Query("UPDATE notes SET deleted_ts = :deletedTs WHERE notebook_id = :notebookId AND deleted_ts = 0")
    fun markNotesDeletedInNotebook(notebookId: Long, deletedTs: Long)

    @Query("UPDATE notes SET deleted_ts = 0 WHERE id = :id")
    fun restoreNote(id: Long)

    @Query("UPDATE notes SET deleted_ts = 0 WHERE notebook_id = :notebookId AND deleted_ts = :deletedTs")
    fun restoreNotesInNotebook(notebookId: Long, deletedTs: Long)

    @Query("DELETE FROM notes WHERE deleted_ts > 0 AND deleted_ts < :olderThan")
    fun permanentlyDeleteNotesOlderThan(olderThan: Long)

    @Query("DELETE FROM notes WHERE deleted_ts > 0")
    fun permanentlyDeleteAllDeletedNotes()

    @Query("DELETE FROM notes WHERE notebook_id = :notebookId AND deleted_ts > 0")
    fun permanentlyDeleteNotesInNotebook(notebookId: Long)

    @Query("SELECT COUNT(*) FROM notes WHERE deleted_ts > 0")
    fun getDeletedNoteCount(): Int

    // Targeted updates for existing notes. A full-row REPLACE from a stale in-memory copy would undo other changes
    // (checklist ticks, locks), so each edit writes only its own columns. Use insertOrUpdate only for new notes and imports.
    // Text is only written to live notes, so a save racing a delete can't bring the note back.
    @Query("UPDATE notes SET value = :value WHERE id = :id AND deleted_ts = 0")
    fun updateValue(id: Long, value: String): Int

    @Query("UPDATE notes SET title = :title WHERE id = :id")
    fun updateTitle(id: Long, title: String)

    @Query("UPDATE notes SET protection_type = :protectionType, protection_hash = :protectionHash WHERE id = :id")
    fun updateProtection(id: Long, protectionType: Int, protectionHash: String)

    @Query("UPDATE notes SET is_read_only = :isReadOnly WHERE id = :id")
    fun updateReadOnly(id: Long, isReadOnly: Boolean)

    @Query("UPDATE notes SET tags = :tags WHERE id = :id")
    fun updateTags(id: Long, tags: String)

    @Query("UPDATE notes SET notebook_id = :notebookId WHERE id = :id")
    fun updateNotebook(id: Long, notebookId: Long)

    @Query("UPDATE notes SET path = :path WHERE id = :id")
    fun updatePath(id: Long, path: String)

    @Query("UPDATE notes SET type = :type WHERE id = :id")
    fun updateType(id: Long, type: NoteType)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(note: Note): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(notes: List<Note>): List<Long>

    @Delete
    fun deleteNote(note: Note)
}
