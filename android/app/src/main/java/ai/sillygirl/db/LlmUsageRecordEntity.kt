package ai.sillygirl.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One completed LLM call persisted for the spending/usage statistics screen.
 *
 * [estimatedCostCny] is the estimated cost in [currency] (CNY for DeepSeek
 * models, USD for OpenAI/Anthropic reference pricing). It stays null when the
 * model has no built-in pricing entry; such calls still count toward tokens.
 */
@Entity(
    tableName = "llm_usage_records",
    indices = [
        Index(value = ["timestamp"], name = "index_llm_usage_records_timestamp")
    ]
)
data class LlmUsageRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val conversationId: Long? = null,
    val provider: String,
    val baseUrl: String,
    val model: String,
    val promptTokens: Int,
    val cachedTokens: Int,
    val completionTokens: Int,
    val reasoningTokens: Int,
    val estimatedCostCny: Double? = null,
    val currency: String = "CNY",
)
