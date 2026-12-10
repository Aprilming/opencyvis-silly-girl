package ai.sillygirl.engine

import ai.sillygirl.action.AskUserQuestion

sealed class AgentState {
    data class Idle(val resultMessage: String? = null) : AgentState()
    data class Running(val step: Int, val thought: String) : AgentState()
    object Paused : AgentState()
    /**
     * The run stopped abnormally. [retryable] is false when the model itself
     * declared the task failed (a deliberate `fail` action), which should not
     * trigger the service's automatic restart supervisor.
     */
    data class Error(
        val message: String,
        val retryable: Boolean = true,
    ) : AgentState()
    data class WaitingForUser(
        val question: String,
        val step: Int,
        val options: List<String> = emptyList(),
        val questions: List<AskUserQuestion> = emptyList()
    ) : AgentState()
    data class WaitingForHandoff(val reason: String, val step: Int) : AgentState()
}
