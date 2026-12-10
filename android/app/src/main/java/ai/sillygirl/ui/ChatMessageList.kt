package ai.sillygirl.ui

class ChatMessageList {

    private val messages = mutableListOf<ChatMessage>()

    data class Change(val type: ChangeType, val index: Int)
    enum class ChangeType { INSERTED, CHANGED, REMOVED, RANGE_REMOVED }

    /** A user turn, used to draw navigation nodes on the conversation rail. */
    data class TurnMarker(val position: Int, val preview: String)

    fun get(index: Int): ChatMessage = messages[index]
    val size: Int get() = messages.size

    fun addMessage(message: ChatMessage): Change {
        messages.add(message)
        return Change(ChangeType.INSERTED, messages.size - 1)
    }

    /** Replace one row in place, e.g. after a question's chips were answered. */
    fun replace(index: Int, message: ChatMessage): Change {
        messages[index] = message
        return Change(ChangeType.CHANGED, index)
    }

    /**
     * Append a tool-call row. When the transient [MessageType.AGENT_CYCLE]
     * line is the last item it is kept pinned below the call that produced it;
     * if something (e.g. a user supplement) was appended after the cycle, the
     * call goes at the true end to preserve chronological order.
     */
    fun addToolCall(message: ChatMessage): Change {
        val cycleIndex = messages.indexOfLast { it.type == MessageType.AGENT_CYCLE }
        if (cycleIndex >= 0 && cycleIndex == messages.lastIndex) {
            messages.add(cycleIndex, message)
            return Change(ChangeType.INSERTED, cycleIndex)
        }
        return addMessage(message)
    }

    fun startCycle(): Change? {
        val idx = messages.indexOfLast { it.type == MessageType.AGENT_CYCLE }
        if (idx < 0) {
            return addMessage(ChatMessage(MessageType.AGENT_CYCLE, ""))
        }
        return null
    }

    fun updateCycleText(text: String): Change? {
        val idx = messages.indexOfLast { it.type == MessageType.AGENT_CYCLE }
        if (idx >= 0) {
            messages[idx] = messages[idx].copy(text = text)
            return Change(ChangeType.CHANGED, idx)
        }
        return null
    }

    fun removeCycle(): Change? {
        val idx = messages.indexOfLast { it.type == MessageType.AGENT_CYCLE }
        if (idx >= 0) {
            messages.removeAt(idx)
            return Change(ChangeType.REMOVED, idx)
        }
        return null
    }

    fun hasCycle(): Boolean = messages.any { it.type == MessageType.AGENT_CYCLE }

    /** True once the user has sent anything — the transcript must stay visible. */
    fun hasUserMessage(): Boolean = messages.any {
        it.type == MessageType.USER_INPUT ||
            it.type == MessageType.USER_ANSWER ||
            it.type == MessageType.USER_SUPPLEMENT
    }

    /** Positions and snippets of every user turn, in transcript order. */
    fun turnMarkers(): List<TurnMarker> = messages.mapIndexedNotNull { index, message ->
        when (message.type) {
            MessageType.USER_INPUT,
            MessageType.USER_ANSWER,
            MessageType.USER_SUPPLEMENT -> TurnMarker(index, message.text)
            else -> null
        }
    }

    fun convertCycleToResult(summary: String): Change {
        val idx = messages.indexOfLast { it.type == MessageType.AGENT_CYCLE }
        if (idx >= 0) {
            messages[idx] = ChatMessage(MessageType.AGENT_RESULT, summary, messages[idx].timestamp)
            return Change(ChangeType.CHANGED, idx)
        }
        return addMessage(ChatMessage(MessageType.AGENT_RESULT, summary))
    }

    fun updateLastAgentStatus(text: String): Change {
        val idx = messages.indexOfLast { it.type == MessageType.AGENT_STATUS }
        if (idx >= 0 && idx == messages.size - 1) {
            messages[idx] = messages[idx].copy(text = text)
            return Change(ChangeType.CHANGED, idx)
        }
        return addMessage(ChatMessage(MessageType.AGENT_STATUS, text))
    }

    fun clear(): Change {
        val size = messages.size
        messages.clear()
        return Change(ChangeType.RANGE_REMOVED, size)
    }
}
