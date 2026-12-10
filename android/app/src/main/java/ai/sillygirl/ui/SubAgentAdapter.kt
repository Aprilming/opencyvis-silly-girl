package ai.sillygirl.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.config.SubAgentDefinition

/**
 * Roster list for Settings › Sub agents.
 *
 * Order is disclosure order in the parent's system prompt, but the built-in
 * entry is pinned first by [ai.sillygirl.config.SubAgentRoster.normalize].
 */
class SubAgentAdapter(
    private val onClick: (SubAgentDefinition) -> Unit,
    private val onLongClick: (SubAgentDefinition) -> Unit,
) : RecyclerView.Adapter<SubAgentAdapter.ViewHolder>() {

    private val items = mutableListOf<SubAgentDefinition>()

    fun submitList(agents: List<SubAgentDefinition>) {
        items.clear()
        items.addAll(agents)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sub_agent, parent, false)
        return ViewHolder(view, onClick, onLongClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (SubAgentDefinition) -> Unit,
        private val onLongClick: (SubAgentDefinition) -> Unit,
    ) : RecyclerView.ViewHolder(itemView) {
        private val nameText: TextView = itemView.findViewById(R.id.text_name)
        private val descriptionText: TextView = itemView.findViewById(R.id.text_description)
        private val metaText: TextView = itemView.findViewById(R.id.text_meta)
        private val badgeText: TextView = itemView.findViewById(R.id.text_badge)

        fun bind(agent: SubAgentDefinition) {
            val context = itemView.context
            nameText.text = agent.name
            descriptionText.text = agent.description.ifBlank { "—" }
            badgeText.visibility = if (agent.isBuiltIn) View.VISIBLE else View.GONE
            badgeText.text = context.getString(R.string.sub_agents_builtin)
            metaText.text = context.getString(
                R.string.sub_agents_meta,
                if (agent.instructions.isBlank()) {
                    context.getString(R.string.sub_agents_no_instructions)
                } else {
                    context.getString(R.string.sub_agents_has_instructions)
                },
            )
            itemView.setOnClickListener { onClick(agent) }
            itemView.setOnLongClickListener {
                onLongClick(agent)
                true
            }
        }
    }
}
