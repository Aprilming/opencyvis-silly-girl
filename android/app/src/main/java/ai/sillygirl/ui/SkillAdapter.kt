package ai.sillygirl.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.db.BundledSkills
import ai.sillygirl.db.SkillEntity

class SkillAdapter(
    private val onClick: (SkillEntity) -> Unit,
    private val onLongClick: (SkillEntity) -> Unit,
    private val onToggle: (SkillEntity) -> Unit
) : RecyclerView.Adapter<SkillAdapter.ViewHolder>() {

    private val items = mutableListOf<SkillEntity>()

    fun submitList(skills: List<SkillEntity>) {
        items.clear()
        items.addAll(skills)
        notifyDataSetChanged()
    }

    fun getItemAt(position: Int): SkillEntity? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_skill, parent, false)
        return ViewHolder(view, onClick, onLongClick, onToggle)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (SkillEntity) -> Unit,
        private val onLongClick: (SkillEntity) -> Unit,
        private val onToggle: (SkillEntity) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val iconBadge: View = itemView.findViewById(R.id.badge_icon_bg)
        private val iconView: ImageView = itemView.findViewById(R.id.icon_skill)
        private val nameText: TextView = itemView.findViewById(R.id.text_name)
        private val descriptionText: TextView = itemView.findViewById(R.id.text_description)
        private val sourceText: TextView = itemView.findViewById(R.id.text_source)
        private val builtinText: TextView = itemView.findViewById(R.id.text_builtin)
        private val metaText: TextView = itemView.findViewById(R.id.text_meta)
        private val enabledText: TextView = itemView.findViewById(R.id.text_enabled)

        fun bind(skill: SkillEntity) {
            val ctx = itemView.context
            nameText.text = skill.name
            descriptionText.text = skill.description.ifBlank { "—" }

            val accent = sourceAccentColor(skill.source)
            iconBadge.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 28))
            iconView.imageTintList = ColorStateList.valueOf(accent)

            if (skill.enabled) {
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

            val contentAlpha = if (skill.enabled) 1f else 0.55f
            iconBadge.alpha = contentAlpha
            nameText.alpha = contentAlpha
            descriptionText.alpha = contentAlpha

            sourceText.text = when (skill.source) {
                SkillEntity.SOURCE_GITHUB -> ctx.getString(R.string.skills_source_github)
                SkillEntity.SOURCE_MINIS -> ctx.getString(R.string.skills_source_minis)
                SkillEntity.SOURCE_SKILLHUB -> ctx.getString(R.string.skills_source_skillhub)
                SkillEntity.SOURCE_BUNDLED -> ctx.getString(R.string.skills_source_bundled)
                else -> ctx.getString(R.string.skills_source_user)
            }
            sourceText.setTextColor(accent)
            sourceText.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 26))

            val builtIn = skill.source == SkillEntity.SOURCE_BUNDLED ||
                BundledSkills.isBundledId(skill.id)
            builtinText.visibility = if (builtIn) View.VISIBLE else View.GONE

            metaText.text = "v${skill.version} · ${skill.useCount}×"

            itemView.setOnClickListener { onClick(skill) }
            itemView.setOnLongClickListener {
                onLongClick(skill)
                true
            }
            enabledText.setOnClickListener { onToggle(skill) }
        }

        private fun sourceAccentColor(source: String): Int = when (source) {
            SkillEntity.SOURCE_BUNDLED -> Color.parseColor("#007AFF")
            SkillEntity.SOURCE_MINIS -> Color.parseColor("#AF52DE")
            SkillEntity.SOURCE_SKILLHUB -> Color.parseColor("#FF9500")
            SkillEntity.SOURCE_GITHUB -> Color.parseColor("#30B0C7")
            else -> Color.parseColor("#34C759")
        }
    }
}
