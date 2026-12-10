package ai.sillygirl.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.text.Spanned
import android.text.util.Linkify
import android.widget.TextView
import androidx.core.content.ContextCompat
import ai.sillygirl.R
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.SoftBreakAddsNewLinePlugin
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.linkify.LinkifyPlugin

/**
 * Shared Markdown renderer for agent chat messages.
 *
 * Uses Markwon with CommonMark + GFM extensions (strikethrough, tables, task lists,
 * autolinks) and soft-break-as-newline behavior suited for conversational LLM output.
 * Caches the [Markwon] instance per UI night-mode & display density so theme switches
 * automatically pick up the updated palette.
 */
object ChatMarkdown {

    @Volatile
    private var cachedKey: Long = Long.MIN_VALUE

    @Volatile
    private var cachedMarkwon: Markwon? = null

    fun render(textView: TextView, markdown: String) {
        if (markdown.isEmpty()) {
            textView.text = ""
            return
        }
        getInstance(textView.context).setMarkdown(textView, markdown)
    }

    fun parse(context: Context, markdown: String): Spanned {
        return getInstance(context).toMarkdown(markdown)
    }

    internal fun getInstance(context: Context): Markwon {
        val config = context.resources.configuration
        val nightMode = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val densityDpi = context.resources.displayMetrics.densityDpi
        val key = (nightMode.toLong() shl 32) or (densityDpi.toLong() and 0xffffffffL)

        val existing = cachedMarkwon
        if (existing != null && cachedKey == key) {
            return existing
        }

        val created = buildMarkwon(context)
        cachedKey = key
        cachedMarkwon = created
        return created
    }

    private fun buildMarkwon(context: Context): Markwon {
        val density = context.resources.displayMetrics.density
        val onSurface = ContextCompat.getColor(context, R.color.home_on_surface)
        val onSurfaceVariant = ContextCompat.getColor(context, R.color.home_on_surface_variant)
        val primary = ContextCompat.getColor(context, R.color.home_primary)
        val codeBg = ContextCompat.getColor(context, R.color.tool_capsule_bg)
        val outline = ContextCompat.getColor(context, R.color.home_outline)
        val outlineStrong = ContextCompat.getColor(context, R.color.home_outline_strong)

        val tableTheme = TableTheme.Builder()
            .tableCellPadding((8 * density).toInt())
            .tableBorderColor(outline)
            .tableBorderWidth((1 * density).toInt().coerceAtLeast(1))
            .tableOddRowBackgroundColor(codeBg)
            .tableHeaderRowBackgroundColor(codeBg)
            .build()

        return Markwon.builder(context)
            .usePlugin(SoftBreakAddsNewLinePlugin.create())
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TablePlugin.create(tableTheme))
            .usePlugin(TaskListPlugin.create(primary, onSurfaceVariant, onSurface))
            .usePlugin(LinkifyPlugin.create(Linkify.WEB_URLS))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .headingTextSizeMultipliers(
                            floatArrayOf(1.35f, 1.25f, 1.15f, 1.08f, 1.0f, 0.95f)
                        )
                        .headingBreakHeight(0)
                        .linkColor(primary)
                        .codeTextColor(onSurface)
                        .codeBlockTextColor(onSurface)
                        .codeBackgroundColor(codeBg)
                        .codeBlockBackgroundColor(codeBg)
                        .codeTypeface(Typeface.MONOSPACE)
                        .codeBlockTypeface(Typeface.MONOSPACE)
                        .codeBlockMargin((12 * density).toInt())
                        .blockQuoteColor(outlineStrong)
                        .blockQuoteWidth((3 * density).toInt().coerceAtLeast(2))
                        .blockMargin((14 * density).toInt())
                        .bulletWidth((5 * density).toInt().coerceAtLeast(3))
                        .thematicBreakColor(outline)
                        .thematicBreakHeight((1 * density).toInt().coerceAtLeast(1))
                }

                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { view, link ->
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            view.context.startActivity(intent)
                        }
                    }
                }
            })
            .build()
    }
}
