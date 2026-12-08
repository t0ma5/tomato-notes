package tomato.notes.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.simplemobiletools.commons.extensions.getProperTextColor
import tomato.notes.databinding.ItemRecycleBinBinding
import tomato.notes.extensions.getPrimaryTextColor
import tomato.notes.models.RecycleBinItem

// ListAdapter calculates the diff on a background thread; rows compare by id and the two shown lines
class RecycleBinAdapter(
    items: List<RecycleBinItem>,
    private val restoreClick: (RecycleBinItem) -> Unit,
    private val deleteClick: (RecycleBinItem) -> Unit
) : ListAdapter<RecycleBinItem, RecycleBinAdapter.ViewHolder>(DIFF_CALLBACK) {

    init {
        updateItems(items)
    }

    class ViewHolder(val binding: ItemRecycleBinBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecycleBinBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        holder.binding.recycleBinTitle.text = item.title
        holder.binding.recycleBinTitle.setTextColor(context.getPrimaryTextColor())
        holder.binding.recycleBinSubtitle.text = item.subtitle
        holder.binding.recycleBinSubtitle.setTextColor(context.getProperTextColor())
        holder.binding.recycleBinRestore.setTextColor(context.getPrimaryTextColor())
        holder.binding.recycleBinDelete.setTextColor(context.getProperTextColor())
        // looked up on each tap, as an unchanged row keeps its views while its item is replaced
        holder.binding.recycleBinRestore.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(restoreClick)
        }
        holder.binding.recycleBinDelete.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(deleteClick)
        }
    }

    fun updateItems(newItems: List<RecycleBinItem>) {
        submitList(newItems.ifEmpty { null })
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<RecycleBinItem>() {
            override fun areItemsTheSame(oldItem: RecycleBinItem, newItem: RecycleBinItem) =
                oldItem.note?.id == newItem.note?.id && oldItem.notebook?.id == newItem.notebook?.id

            override fun areContentsTheSame(oldItem: RecycleBinItem, newItem: RecycleBinItem) =
                oldItem.title == newItem.title && oldItem.subtitle == newItem.subtitle
        }
    }
}
