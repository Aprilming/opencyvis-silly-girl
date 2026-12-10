package ai.sillygirl.action

import org.junit.Assert.*
import org.junit.Test

class AskUserQuestionTest {

    @Test
    fun `parses structured questions with descriptions and tabs`() {
        val raw = listOf(
            mapOf(
                "header" to "地理位置",
                "question" to "你要查询哪个城市的天气？",
                "options" to listOf(
                    mapOf("label" to "杭州", "description" to "浙江省杭州市"),
                    mapOf("label" to "北京", "description" to "北京市")
                )
            ),
            mapOf(
                "header" to "时间",
                "question" to "你要查询哪一天的天气？",
                "multiSelect" to false,
                "options" to listOf(
                    mapOf("label" to "今天", "description" to "2026年12月9日")
                )
            )
        )

        val questions = AskUserQuestion.parse(raw)

        assertEquals(2, questions.size)
        assertEquals("地理位置", questions[0].header)
        assertEquals("你要查询哪个城市的天气？", questions[0].question)
        assertEquals("杭州", questions[0].options[0].label)
        assertEquals("浙江省杭州市", questions[0].options[0].description)
        assertEquals("时间", questions[1].header)
    }

    @Test
    fun `accepts plain string options`() {
        val questions = AskUserQuestion.parse(
            listOf(
                mapOf(
                    "header" to "确认",
                    "question" to "确认提交吗？",
                    "options" to listOf("确认", "取消")
                )
            )
        )
        assertEquals(1, questions.size)
        assertEquals(listOf("确认", "取消"), questions[0].options.map { it.label })
    }

    @Test
    fun `drops blank questions and options and caps lists`() {
        val raw = listOf(
            mapOf("header" to "", "question" to "  ", "options" to listOf("a")),
            mapOf(
                "header" to "H",
                "question" to "Q",
                "options" to (1..12).map { "选项$it" }
            )
        )
        val questions = AskUserQuestion.parse(raw)
        assertEquals(1, questions.size)
        assertEquals(AskUserQuestion.MAX_OPTIONS, questions[0].options.size)
    }

    @Test
    fun `missing header falls back to question text`() {
        val questions = AskUserQuestion.parse(
            listOf(mapOf("question" to "你要查询哪个城市？", "options" to listOf("上海")))
        )
        assertEquals(1, questions.size)
        assertTrue(questions[0].header.isNotBlank())
        assertEquals("你要查询哪个城市？", questions[0].question)
    }

    @Test
    fun `parses multiSelect flag`() {
        val questions = AskUserQuestion.parse(
            listOf(
                mapOf(
                    "header" to "应用",
                    "question" to "打开哪些应用？",
                    "multiSelect" to true,
                    "options" to listOf("微信", "支付宝")
                )
            )
        )
        assertTrue(questions[0].multiSelect)
    }

    @Test
    fun `parse returns empty for invalid input`() {
        assertTrue(AskUserQuestion.parse(null).isEmpty())
        assertTrue(AskUserQuestion.parse("not a list").isEmpty())
        assertTrue(AskUserQuestion.parse(listOf("bad", 42)).isEmpty())
    }
}
