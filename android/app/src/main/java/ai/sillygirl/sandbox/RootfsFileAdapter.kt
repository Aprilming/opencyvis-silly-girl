package ai.sillygirl.sandbox

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.databinding.ItemRootfsFileBinding
import java.io.File

/** One directory entry as the browser resolved it (symlinks followed inside the rootfs). */
data class RootfsEntry(
    val file: File,
    val isDirectory: Boolean,
    val size: Long,
)

/** Read-only listing for [RootfsFileBrowserActivity]. */
class RootfsFileAdapter(
    private val onClick: (RootfsEntry) -> Unit,
) : RecyclerView.Adapter<RootfsFileAdapter.Holder>() {

    private val items = ArrayList<RootfsEntry>()

    fun submit(entries: List<RootfsEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemRootfsFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], onClick)
    }

    class Holder(private val binding: ItemRootfsFileBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: RootfsEntry, onClick: (RootfsEntry) -> Unit) {
            val context = binding.root.context
            binding.name.text = entry.file.name
            binding.icon.setImageResource(
                if (entry.isDirectory) R.drawable.ic_rootfs_folder else R.drawable.ic_rootfs_file,
            )
            binding.icon.setColorFilter(
                ContextCompat.getColor(
                    context,
                    if (entry.isDirectory) R.color.home_primary else R.color.home_on_surface_muted,
                ),
            )
            binding.chevron.visibility = if (entry.isDirectory) View.VISIBLE else View.GONE
            binding.meta.visibility = View.GONE

            if (entry.isDirectory) {
                binding.size.visibility = View.GONE
            } else {
                binding.size.visibility = View.VISIBLE
                binding.size.text = Formatter.formatFileSize(context, entry.size)
            }

            binding.root.setOnClickListener { onClick(entry) }
        }
    }
}
