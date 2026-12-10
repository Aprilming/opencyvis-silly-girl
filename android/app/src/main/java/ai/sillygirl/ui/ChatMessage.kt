package ai.sillygirl.ui

import ai.sillygirl.action.AskUserQuestion

data class ChatMessage(
    val type: MessageType,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    /** Base64 JPEG of an image the user attached to this message, if any. */
    val imageBase64: String? = null,
    /** App-private file for a persisted step screenshot (agent rows). */
    val imagePath: String? = null,
    /** Tappable answer shortcuts attached to an AGENT_QUESTION row. */
    val options: List<String> = emptyList(),
    /** Structured multi-question card attached to an AGENT_QUESTION row. */
    val questions: List<AskUserQuestion> = emptyList(),
    /** True once the user has answered, so stale option chips are not shown. */
    val optionsAnswered: Boolean = false
)

enum class MessageType {
    USER_INPUT,
    AGENT_STATUS,
    AGENT_DEBUG,
    AGENT_QUESTION,
    USER_ANSWER,
    USER_SUPPLEMENT,
    AGENT_RESULT,
    AGENT_CYCLE,
    AGENT_TOOL,
    /** Empty-text row carrying a persisted step screenshot ([imagePath]). */
    AGENT_SCREENSHOT,
    SYSTEM
}
