package ai.sillygirl.ui

import android.content.Context
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.URLSpan
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import ai.sillygirl.R
import io.noties.markwon.core.spans.CodeBlockSpan
import io.noties.markwon.core.spans.CodeSpan
import io.noties.markwon.core.spans.HeadingSpan
import io.noties.markwon.core.spans.StrongEmphasisSpan
import io.noties.markwon.ext.tables.TableRowSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatMarkdownTest {

    private val context: Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        R.style.Theme_SillyGirl,
    )

    @Test
    fun `renders headings bold code strikethrough links and tables`() {
        val md = """
            # Title

            Here is **bold**, `inline`, ~~old~~, and [link](https://example.com).

            ```kotlin
            val x = 1
            ```

            | Col A | Col B |
            | --- | --- |
            | 1 | 2 |
        """.trimIndent()

        val textView = TextView(context)
        ChatMarkdown.render(textView, md)

        val rendered = textView.text
        val plain = rendered.toString()

        assertFalse("Raw heading syntax should be stripped", plain.contains("# Title"))
        assertTrue("Heading text should remain", plain.contains("Title"))
        assertFalse("Raw bold markers should be stripped", plain.contains("**bold**"))
        assertTrue("Bold text should remain", plain.contains("bold"))
        assertFalse("Raw strikethrough markers should be stripped", plain.contains("~~old~~"))
        assertFalse("Raw link syntax should be stripped", plain.contains("[link](https://example.com)"))
        assertTrue("Link label should remain", plain.contains("link"))

        val spanned = rendered as Spanned
        assertTrue(spanned.getSpans(0, spanned.length, HeadingSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, StrongEmphasisSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, CodeSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, CodeBlockSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, StrikethroughSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, URLSpan::class.java).isNotEmpty())
        assertTrue(spanned.getSpans(0, spanned.length, TableRowSpan::class.java).isNotEmpty())
    }

    @Test
    fun `preserves single newlines as line breaks`() {
        val textView = TextView(context)
        ChatMarkdown.render(textView, "第一行\n第二行")
        assertEquals("第一行\n第二行", textView.text.toString())
    }

    @Test
    fun `chat adapter renders markdown for agent messages and keeps user messages plain`() {
        val adapter = ChatAdapter()
        adapter.addMessage(ChatMessage(MessageType.USER_INPUT, "Keep **raw** syntax"))
        adapter.addMessage(ChatMessage(MessageType.AGENT_RESULT, "Render **bold** text"))

        val parent = FrameLayout(context)

        val userHolder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(userHolder, 0)
        val userText = userHolder.itemView.findViewById<TextView>(R.id.text_message).text.toString()
        assertEquals("Keep **raw** syntax", userText)

        val agentHolder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(agentHolder, 1)
        val agentCharSeq = agentHolder.itemView.findViewById<TextView>(R.id.text_message).text
        assertEquals("Render bold text", agentCharSeq.toString())
        val spanned = agentCharSeq as Spanned
        assertTrue(spanned.getSpans(0, spanned.length, StrongEmphasisSpan::class.java).isNotEmpty())
    }
}
