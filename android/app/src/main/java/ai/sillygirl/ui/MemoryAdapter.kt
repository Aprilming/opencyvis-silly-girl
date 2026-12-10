package ai.sillygirl.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.db.GlobalMemoryEntity
import java.util.Locale

class MemoryAdapter(
    private val onClick: (GlobalMemoryEntity) -> Unit,
    private val onLongClick: (GlobalMemoryEntity) -> Unit
) : RecyclerView.Adapter<MemoryAdapter.ViewHolder>() {

    private val items = mutableListOf<GlobalMemoryEntity>()

    fun submitList(memories: List<GlobalMemoryEntity>) {
        items.clear()
        items.addAll(memories)
        notifyDataSetChanged()
    }

    fun getItemAt(position: Int): GlobalMemoryEntity? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_memory, parent, false)
        return ViewHolder(view, onClick, onLongClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (GlobalMemoryEntity) -> Unit,
        private val onLongClick: (GlobalMemoryEntity) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val iconBadge: View = itemView.findViewById(R.id.badge_icon_bg)
        private val iconView: ImageView = itemView.findViewById(R.id.icon_memory)
        private val keyText: TextView = itemView.findViewById(R.id.text_key)
        private val valueText: TextView = itemView.findViewById(R.id.text_value)
        private val enabledText: TextView = itemView.findViewById(R.id.text_enabled)
        private val categoryText: TextView = itemView.findViewById(R.id.text_category)
        private val sourceText: TextView = itemView.findViewById(R.id.text_source)
        private val updatedText: TextView = itemView.findViewById(R.id.text_updated)

        fun bind(memory: GlobalMemoryEntity) {
            val ctx = itemView.context
            keyText.text = memory.key
            valueText.text = memory.value

            val accent = categoryAccentColor(ctx, memory.category)
            iconBadge.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 28))
            iconView.imageTintList = ColorStateList.valueOf(accent)

            if (memory.enabled) {
                val green = ContextCompat.getColor(ctx, R.color.home_status_running)
                enabledText.text = ctx.getString(R.string.memory_status_enabled)
                enabledText.setTextColor(green)
                enabledText.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(green, 28))
            } else {
                val muted = ContextCompat.getColor(ctx, R.color.home_on_surface_muted)
                enabledText.text = ctx.getString(R.string.memory_status_disabled)
                enabledText.setTextColor(muted)
                enabledText.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 24))
            }

            val contentAlpha = if (memory.enabled) 1f else 0.55f
            iconBadge.alpha = contentAlpha
            keyText.alpha = contentAlpha
            valueText.alpha = contentAlpha

            val category = memory.category.trim()
            if (category.isEmpty()) {
                val muted = ContextCompat.getColor(ctx, R.color.home_on_surface_muted)
                categoryText.text = ctx.getString(R.string.memory_uncategorized)
                categoryText.setTextColor(muted)
                categoryText.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 22))
            } else {
                categoryText.text = category
                categoryText.setTextColor(accent)
                categoryText.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 26))
            }

            sourceText.text = when (memory.source) {
                GlobalMemoryEntity.SOURCE_AI -> ctx.getString(R.string.memory_source_ai)
                GlobalMemoryEntity.SOURCE_AUTO -> ctx.getString(R.string.memory_source_auto)
                else -> ctx.getString(R.string.memory_source_user)
            }
            updatedText.text = DateFormat.format("MM-dd HH:mm", memory.updatedAt)

            itemView.setOnClickListener { onClick(memory) }
            itemView.setOnLongClickListener {
                onLongClick(memory)
                true
            }
        }

        private fun categoryAccentColor(ctx: android.content.Context, rawCategory: String): Int {
            return when (rawCategory.trim().lowercase(Locale.ROOT)) {
                "profile" -> Color.parseColor("#007AFF")
                "preference" -> Color.parseColor("#FF9500")
                "workflow" -> Color.parseColor("#AF52DE")
                "fact" -> Color.parseColor("#30B0C7")
                else -> ContextCompat.getColor(ctx, R.color.home_on_surface_variant)
            }
        }
    }
}
