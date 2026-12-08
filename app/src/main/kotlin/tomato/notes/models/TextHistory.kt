package tomato.notes.models

class TextHistory {
    var position = 0
    val history = ArrayList<TextHistoryItem>()

    // Characters held by all entries, so a long editing session can't grow the history without limit
    private var totalChars = 0

    fun getPrevious(): TextHistoryItem? {
        if (position == 0) {
            return null
        }
        position--
        return history[position]
    }

    fun getNext(): TextHistoryItem? {
        if (position >= history.size) {
            return null
        }

        val item = history[position]
        position++
        return item
    }

    fun add(item: TextHistoryItem) {
        while (history.size > position) {
            totalChars -= history.removeAt(history.lastIndex).charCount()
        }

        history.add(item)
        totalChars += item.charCount()
        position++

        // the oldest edits go first, the newest one always stays
        while (history.size > MAX_ENTRIES || (totalChars > MAX_CHARS && history.size > 1)) {
            totalChars -= history.removeAt(0).charCount()
            position--
        }
    }

    private fun TextHistoryItem.charCount() = (before?.length ?: 0) + (after?.length ?: 0)

    companion object {
        private const val MAX_ENTRIES = 500

        // about 1 MB, a char takes two bytes
        private const val MAX_CHARS = 500 * 1000
    }
}
