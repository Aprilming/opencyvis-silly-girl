package ai.sillygirl.action

import org.json.JSONArray
import org.json.JSONObject

/** One selectable answer in an [AskUserQuestion]. */
data class AskUserOption(
    val label: String,
    val description: String = ""
)

/**
 * A structured question shown as a tabbed card in the chat.
 *
 * The LLM may ask several related questions in one turn (for example city and
 * date for a weather lookup). Each question gets a short tab [header], the
 * prompt, and optional tappable [options]. A free-form answer is always
 * available through the composer and through the card's "其他" choice.
 */
data class AskUserQuestion(
    val header: String,
    val question: String,
    val options: List<AskUserOption> = emptyList(),
    val multiSelect: Boolean = false
) {
    companion object {
        const val MAX_QUESTIONS = 4
        const val MAX_OPTIONS = 6

        /** Parse the `questions` argument returned by the model. */
        fun parse(raw: Any?): List<AskUserQuestion> {
            val items = when (raw) {
                is List<*> -> raw
                is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
                else -> return emptyList()
            }
            return items
                .mapNotNull { parseOne(it) }
                .take(MAX_QUESTIONS)
        }

        private fun parseOne(raw: Any?): AskUserQuestion? {
            val map = asMap(raw) ?: return null
            val header = map.string("header") ?: map.string("title") ?: ""
            val question = map.string("question")
                ?: map.string("prompt")
                ?: map.string("text")
                ?: header
            if (question.isBlank() && header.isBlank()) return null

            val options = parseOptions(map["options"])
            return AskUserQuestion(
                header = header.ifBlank { question.take(8) },
                question = question.ifBlank { header },
                options = options,
                multiSelect = map.boolean("multiSelect") ?: map.boolean("multi_select") ?: false
            )
        }

        private fun parseOptions(raw: Any?): List<AskUserOption> {
            val items = when (raw) {
                is List<*> -> raw
                is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
                else -> return emptyList()
            }
            return items.mapNotNull { item ->
                when (item) {
                    is String -> item.trim().takeIf { it.isNotEmpty() }?.let { AskUserOption(it) }
                    else -> {
                        val map = asMap(item) ?: return@mapNotNull null
                        val label = map.string("label")
                            ?: map.string("value")
                            ?: map.string("text")
                            ?: return@mapNotNull null
                        val description = map.string("description")
                            ?: map.string("hint")
                            ?: ""
                        label.trim().takeIf { it.isNotEmpty() }?.let {
                            AskUserOption(it, description.trim())
                        }
                    }
                }
            }.distinctBy { it.label.lowercase() }.take(MAX_OPTIONS)
        }

        private fun asMap(value: Any?): Map<*, *>? = when (value) {
            is Map<*, *> -> value
            is JSONObject -> {
                val result = mutableMapOf<String, Any?>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    result[key] = value.opt(key)
                }
                result
            }
            else -> null
        }

        private fun Map<*, *>.string(key: String): String? =
            (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

        private fun Map<*, *>.boolean(key: String): Boolean? = when (val value = this[key]) {
            is Boolean -> value
            is String -> when (value.trim().lowercase()) {
                "true", "yes", "1" -> true
                "false", "no", "0" -> false
                else -> null
            }
            else -> null
        }
    }
}
