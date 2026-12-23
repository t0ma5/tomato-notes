package tomato.notes.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.simplemobiletools.commons.extensions.beVisibleIf
import com.simplemobiletools.commons.extensions.getProperTextColor
import tomato.notes.databinding.ItemSearchResultBinding
import tomato.notes.extensions.getPrimaryTextColor
import tomato.notes.helpers.NoteSearchResult

// ListAdapter calculates the diff on a background thread; rows compare by id and the two shown lines
class SearchResultsAdapter(
    items: List<NoteSearchResult>,
    private val itemClick: (NoteSearchResult) -> Unit
) : ListAdapter<NoteSearchResult, SearchResultsAdapter.ViewHolder>(DIFF_CALLBACK) {

    init {
        updateItems(items)
    }

    class ViewHolder(val binding: ItemSearchResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        holder.binding.searchResultTitle.text = item.title
        holder.binding.searchResultTitle.setTextColor(holder.itemView.context.getPrimaryTextColor())
        holder.binding.searchResultSubtitle.beVisibleIf(item.subtitle.isNotEmpty())
        holder.binding.searchResultSubtitle.text = item.subtitle
        holder.binding.searchResultSubtitle.setTextColor(holder.itemView.context.getProperTextColor())
        // looked up on each tap, as an unchanged row keeps its views while its item is replaced
        holder.itemView.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(itemClick)
        }
    }

    // An empty list is passed as null, which clears the rows at once instead of after a background diff
    fun updateItems(newItems: List<NoteSearchResult>) {
        submitList(newItems.ifEmpty { null })
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<NoteSearchResult>() {
            override fun areItemsTheSame(oldItem: NoteSearchResult, newItem: NoteSearchResult) =
                oldItem.note.id == newItem.note.id

            override fun areContentsTheSame(oldItem: NoteSearchResult, newItem: NoteSearchResult) =
                oldItem.title == newItem.title && oldItem.subtitle == newItem.subtitle
        }
    }
}
