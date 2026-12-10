package ai.sillygirl.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import ai.sillygirl.R

class ChatAdapter(
    private val onMessageLongClick: ((ChatMessage, View) -> Unit)? = null,
    private val onOptionSelected: ((String) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val data = ChatMessageList()

    companion object {
        private const val TYPE_USER = 0
        private const val TYPE_AGENT = 1
        private const val TYPE_SYSTEM = 2
        private const val TYPE_CYCLE = 3
        private const val TYPE_TOOL = 4

        /** Downsample stored screenshots to this long edge before display. */
        private const val MAX_IMAGE_PX = 720

        /** Avoid re-decoding the same screenshots while the user scrolls. */
        private val imageCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    fun addMessage(message: ChatMessage) {
        data.addMessage(message).notify()
    }

    fun addToolCall(message: ChatMessage) {
        data.addToolCall(message).notify()
    }

    /** Append a transcript row that belongs before the transient thinking line. */
    fun addInlineMessage(message: ChatMessage) {
        data.addToolCall(message).notify()
    }

    fun startCycle() {
        data.startCycle()?.notify()
    }

    fun updateCycleText(text: String) {
        data.updateCycleText(text)?.notify()
    }

    fun removeCycle() {
        data.removeCycle()?.notify()
    }

    fun hasCycle(): Boolean = data.hasCycle()

    fun hasUserMessage(): Boolean = data.hasUserMessage()

    fun turnMarkers(): List<ChatMessageList.TurnMarker> = data.turnMarkers()

    fun convertCycleToResult(summary: String) {
        data.convertCycleToResult(summary).notify()
    }

    fun updateLastAgentStatus(text: String) {
        data.updateLastAgentStatus(text).notify()
    }

    /** Hide the option chips on one question row after it has been answered. */
    fun markQuestionAnswered(position: Int) {
        if (position !in 0 until data.size) return
        val message = data.get(position)
        if (message.type != MessageType.AGENT_QUESTION) return
        if (message.optionsAnswered && message.options.isEmpty()) return
        data.replace(position, message.copy(options = emptyList(), optionsAnswered = true)).notify()
    }

    /** Hide every pending question's chips once the user answers in the composer. */
    fun markAllQuestionsAnswered() {
        for (index in 0 until data.size) {
            val message = data.get(index)
            if (message.type == MessageType.AGENT_QUESTION && !message.optionsAnswered) {
                data.replace(
                    index,
                    message.copy(options = emptyList(), optionsAnswered = true)
                ).notify()
            }
        }
    }

    fun clear() {
        val change = data.clear()
        notifyItemRangeRemoved(0, change.index)
    }

    override fun getItemCount() = data.size

    override fun getItemViewType(position: Int): Int {
        return when (data.get(position).type) {
            MessageType.USER_INPUT, MessageType.USER_ANSWER, MessageType.USER_SUPPLEMENT -> TYPE_USER
            MessageType.AGENT_CYCLE -> TYPE_CYCLE
            MessageType.AGENT_TOOL -> TYPE_TOOL
            MessageType.AGENT_STATUS, MessageType.AGENT_DEBUG, MessageType.AGENT_QUESTION,
            MessageType.AGENT_RESULT, MessageType.AGENT_SCREENSHOT -> TYPE_AGENT
            MessageType.SYSTEM -> TYPE_SYSTEM
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_CYCLE -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chat_cycle, parent, false)
                CycleViewHolder(view)
            }
            TYPE_TOOL -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chat_tool, parent, false)
                ToolViewHolder(view)
            }
            TYPE_AGENT -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chat_agent, parent, false)
                TextViewHolder(view)
            }
            TYPE_SYSTEM -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chat_system, parent, false)
                TextViewHolder(view)
            }
            else -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chat_user, parent, false)
                TextViewHolder(view)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is CycleViewHolder -> holder.bind(data.get(position))
            is ToolViewHolder -> holder.bind(data.get(position))
            is TextViewHolder -> {
                val optionHandler = onOptionSelected?.let { select ->
                    { option: String ->
                        markQuestionAnswered(holder.adapterPosition)
                        select(option)
                    }
                }
                holder.bind(data.get(position), optionHandler)
                val message = data.get(position)
                // Add long-click listener for agent messages
                if (message.type == MessageType.USER_INPUT) {
                    holder.itemView.setOnLongClickListener { view ->
                        onMessageLongClick?.invoke(message, view)
                        true
                    }
                } else {
                    holder.itemView.setOnLongClickListener(null)
                }
            }
        }
    }

    private fun ChatMessageList.Change.notify() {
        when (type) {
            ChatMessageList.ChangeType.INSERTED -> notifyItemInserted(index)
            ChatMessageList.ChangeType.CHANGED -> notifyItemChanged(index)
            ChatMessageList.ChangeType.REMOVED -> notifyItemRemoved(index)
            ChatMessageList.ChangeType.RANGE_REMOVED -> notifyItemRangeRemoved(0, index)
        }
    }

    class TextViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textView: TextView = itemView.findViewById(R.id.text_message)
        private val imageView: ImageView? = itemView.findViewById(R.id.image_message)
        private val optionGroup: ChipGroup? = itemView.findViewById(R.id.question_options)
        private val questionCard: AskUserQuestionCard? = itemView.findViewById(R.id.ask_user_card)

        fun bind(message: ChatMessage, onOptionSelected: ((String) -> Unit)? = null) {
            val showCard = questionCard != null &&
                message.questions.isNotEmpty() &&
                !message.optionsAnswered &&
                onOptionSelected != null

            val useMarkdown = when (message.type) {
                MessageType.AGENT_RESULT,
                MessageType.AGENT_QUESTION,
                MessageType.AGENT_STATUS -> true
                else -> false
            }

            if (useMarkdown && !showCard && message.text.isNotEmpty()) {
                ChatMarkdown.render(textView, message.text)
            } else {
                textView.movementMethod = null
                textView.text = message.text
            }
            textView.visibility = when {
                showCard -> View.GONE
                message.text.isEmpty() -> View.GONE
                else -> View.VISIBLE
            }

            questionCard?.let { card ->
                if (showCard) {
                    card.visibility = View.VISIBLE
                    card.onRequestScroll = {
                        val parent = itemView.parent as? RecyclerView
                        val position = adapterPosition
                        if (parent != null && position != RecyclerView.NO_POSITION) {
                            parent.post {
                                val last = (parent.adapter?.itemCount ?: 1) - 1
                                parent.smoothScrollToPosition(if (position == last) last else position)
                            }
                        }
                    }
                    card.bind(message.questions) { answer ->
                        onOptionSelected?.invoke(answer)
                    }
                } else {
                    card.visibility = View.GONE
                }
            }

            optionGroup?.let { group ->
                if (!showCard && message.options.isNotEmpty() &&
                    !message.optionsAnswered && onOptionSelected != null
                ) {
                    QuestionOptions.render(group, message.options) { option ->
                        onOptionSelected.invoke(option)
                    }
                } else {
                    group.removeAllViews()
                    group.visibility = View.GONE
                }
            }

            if (imageView == null) return
            val base64 = message.imageBase64
            val path = message.imagePath
            when {
                !base64.isNullOrEmpty() -> {
                    val bitmap = runCatching {
                        val bytes = Base64.decode(base64, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                    if (bitmap != null) {
                        imageView.setImageBitmap(bitmap)
                        imageView.visibility = View.VISIBLE
                    } else {
                        imageView.visibility = View.GONE
                    }
                }
                !path.isNullOrEmpty() -> {
                    val bitmap = imageCache.get(path)
                        ?: decodeSampled(path, MAX_IMAGE_PX)?.also { imageCache.put(path, it) }
                    if (bitmap != null) {
                        imageView.setImageBitmap(bitmap)
                        imageView.visibility = View.VISIBLE
                    } else {
                        imageView.setImageDrawable(null)
                        imageView.visibility = View.GONE
                    }
                }
                else -> {
                    imageView.visibility = View.GONE
                    imageView.setImageDrawable(null)
                }
            }
        }

        /** Decode a file-backed step screenshot without loading the full bitmap. */
        private fun decodeSampled(path: String, maxPx: Int): android.graphics.Bitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) {
                    sample *= 2
                }
                val options = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(path, options)
            }.getOrNull()
        }
    }

    class CycleViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textView: TypewriterTextView = itemView.findViewById(R.id.cycle_text)
        fun bind(message: ChatMessage) {
            textView.animateText(message.text)
        }
    }

    class ToolViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconView: ImageView = itemView.findViewById(R.id.tool_icon)
        private val titleView: TextView = itemView.findViewById(R.id.tool_title)
        private val detailView: TextView = itemView.findViewById(R.id.tool_detail)
        private val metaView: TextView = itemView.findViewById(R.id.tool_meta)

        fun bind(message: ChatMessage) {
            val context = itemView.context
            val payload = ToolCallPayload.decode(message.text)
            if (payload == null) {
                // Unknown/legacy payload: keep the row readable instead of blank.
                iconView.setImageResource(R.drawable.ic_settings_tune)
                titleView.text = message.text
                detailView.visibility = View.GONE
                metaView.visibility = View.GONE
                return
            }

            iconView.setImageResource(ToolCallUi.iconRes(payload.actionType))
            iconView.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(
                    context,
                    if (payload.success) R.color.home_primary else R.color.home_status_error
                )
            )

            titleView.text = context.getString(ToolCallUi.titleRes(payload.actionType))
            val detail = ToolCallUi.detail(payload)
            detailView.text = detail
            detailView.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE

            val meta = when {
                !payload.success && payload.durationMs > 0 ->
                    context.getString(R.string.tool_failed_duration, ToolCallUi.duration(payload.durationMs))
                !payload.success -> context.getString(R.string.tool_failed)
                payload.durationMs > 0 -> ToolCallUi.duration(payload.durationMs)
                else -> ""
            }
            metaView.text = meta
            metaView.visibility = if (meta.isBlank()) View.GONE else View.VISIBLE
            metaView.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (payload.success) R.color.home_on_surface_muted else R.color.home_status_error
                )
            )
        }
    }
}
