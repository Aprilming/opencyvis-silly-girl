package ai.sillygirl.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.config.ProviderProfile

class AiProfileAdapter(
    private val onSelect: (ProviderProfile) -> Unit,
    private val onEdit: (ProviderProfile) -> Unit,
    private val onMore: (View, ProviderProfile) -> Unit,
) : RecyclerView.Adapter<AiProfileAdapter.ViewHolder>() {

    private val items = mutableListOf<ProviderProfile>()
    private var activeName: String = ""

    fun submitList(profiles: List<ProviderProfile>, activeProfileName: String) {
        items.clear()
        items.addAll(profiles)
        activeName = activeProfileName
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_ai_profile, parent, false)
        return ViewHolder(view, onSelect, onEdit, onMore)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val profile = items[position]
        holder.bind(profile, profile.name == activeName)
    }

    class ViewHolder(
        itemView: View,
        private val onSelect: (ProviderProfile) -> Unit,
        private val onEdit: (ProviderProfile) -> Unit,
        private val onMore: (View, ProviderProfile) -> Unit,
    ) : RecyclerView.ViewHolder(itemView) {
        private val cardRoot: View = itemView.findViewById(R.id.card_root)
        private val radioIndicator: FrameLayout = itemView.findViewById(R.id.radio_indicator)
        private val radioCheck: ImageView = itemView.findViewById(R.id.radio_check)
        private val nameText: TextView = itemView.findViewById(R.id.text_name)
        private val activeBadge: TextView = itemView.findViewById(R.id.text_active_badge)
        private val providerText: TextView = itemView.findViewById(R.id.text_provider)
        private val modelText: TextView = itemView.findViewById(R.id.text_model)
        private val metaText: TextView = itemView.findViewById(R.id.text_meta)
        private val editButton: ImageButton = itemView.findViewById(R.id.btn_edit)
        private val moreButton: ImageButton = itemView.findViewById(R.id.btn_more)

        fun bind(profile: ProviderProfile, isActive: Boolean) {
            val context = itemView.context
            cardRoot.setBackgroundResource(
                if (isActive) R.drawable.bg_ai_profile_card_active
                else R.drawable.bg_ai_profile_card
            )
            radioIndicator.setBackgroundResource(
                if (isActive) R.drawable.bg_ai_radio_active
                else R.drawable.bg_ai_radio_inactive
            )
            radioCheck.visibility = if (isActive) View.VISIBLE else View.GONE
            activeBadge.visibility = if (isActive) View.VISIBLE else View.GONE

            nameText.text = profile.name
            providerText.text = providerLabel(profile.provider)
            modelText.text = profile.model.ifBlank { context.getString(R.string.pref_not_set) }

            val keyLabel = when {
                profile.apiKey.isNotBlank() ->
                    context.getString(R.string.ai_profiles_key_set, maskKey(profile.apiKey))
                profile.provider == ConfigRepository.PROVIDER_OLLAMA ->
                    context.getString(R.string.ai_profiles_key_optional)
                else ->
                    context.getString(R.string.ai_profiles_key_unset)
            }
            val urlLabel = profile.baseUrl.ifBlank { context.getString(R.string.pref_not_set) }
            metaText.text = "$urlLabel · $keyLabel"

            cardRoot.setOnClickListener { onSelect(profile) }
            editButton.setOnClickListener { onEdit(profile) }
            moreButton.setOnClickListener { onMore(it, profile) }
        }

        private fun providerLabel(provider: String): String = when (provider) {
            ConfigRepository.PROVIDER_ANTHROPIC -> "Anthropic"
            ConfigRepository.PROVIDER_OLLAMA -> "Ollama"
            ConfigRepository.PROVIDER_KIMI -> "Kimi"
            ConfigRepository.PROVIDER_DEEPSEEK -> "DeepSeek"
            ConfigRepository.PROVIDER_GLM -> "GLM"
            else -> "OpenAI Compatible"
        }

        private fun maskKey(key: String): String = when {
            key.length <= 8 -> "••••"
            else -> "${key.take(4)}••••${key.takeLast(4)}"
        }
    }
}
