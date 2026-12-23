package tomato.notes.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.widget.TooltipCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.simplemobiletools.commons.extensions.applyColorFilter
import com.simplemobiletools.commons.extensions.beVisibleIf
import com.simplemobiletools.commons.extensions.getProperTextColor
import tomato.notes.databinding.ItemRecycleBinBinding
import tomato.notes.extensions.getPrimaryTextColor
import tomato.notes.models.Note

// ListAdapter calculates the diff on a background thread; rows compare by id and the two shown lines
class RecycleBinAdapter(
    items: List<Note>,
    private val restoreClick: (Note) -> Unit,
    private val deleteClick: (Note) -> Unit
) : ListAdapter<Note, RecycleBinAdapter.ViewHolder>(DIFF_CALLBACK) {

    init {
        updateItems(items)
    }

    class ViewHolder(val binding: ItemRecycleBinBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecycleBinBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        // icon-only buttons show their name on a long press
        arrayOf(binding.recycleBinRestore, binding.recycleBinDelete).forEach {
            TooltipCompat.setTooltipText(it, it.contentDescription)
        }
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        holder.binding.recycleBinTitle.text = item.title
        holder.binding.recycleBinTitle.setTextColor(context.getPrimaryTextColor())
        val tags = item.formattedTags()
        holder.binding.recycleBinSubtitle.beVisibleIf(tags.isNotEmpty())
        holder.binding.recycleBinSubtitle.text = tags
        holder.binding.recycleBinSubtitle.setTextColor(context.getProperTextColor())
        holder.binding.recycleBinRestore.applyColorFilter(context.getPrimaryTextColor())
        holder.binding.recycleBinDelete.applyColorFilter(context.getProperTextColor())
        // looked up on each tap, as an unchanged row keeps its views while its item is replaced
        holder.binding.recycleBinRestore.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(restoreClick)
        }
        holder.binding.recycleBinDelete.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(deleteClick)
        }
    }

    fun updateItems(newItems: List<Note>) {
        submitList(newItems.ifEmpty { null })
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<Note>() {
            override fun areItemsTheSame(oldItem: Note, newItem: Note) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: Note, newItem: Note) =
                oldItem.title == newItem.title && oldItem.tags == newItem.tags
        }
    }
}
