package ai.sillygirl.ui

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import ai.sillygirl.R
import ai.sillygirl.db.ConversationEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DrawerHistoryAdapterPinnedTest {

    private val context: Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        R.style.Theme_SillyGirl,
    )

    private fun conversation(
        title: String,
        updatedAt: Long,
        pinned: Boolean = false,
    ) = ConversationEntity(
        title = title,
        status = "completed",
        createdAt = updatedAt,
        updatedAt = updatedAt,
        pinned = pinned,
    )

    @Test
    fun `pinned conversation gets its own group above the date groups`() {
        val now = System.currentTimeMillis()
        val adapter = DrawerHistoryAdapter(context, {}, {})
        adapter.submitList(
            listOf(
                conversation("recent", now),
                conversation("pinned", now, pinned = true),
            )
        )

        // Pinned header + pinned row + today header + recent row.
        assertEquals(4, adapter.getItemCount())

        val parent = FrameLayout(context)
        val header = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(header, 0)
        assertEquals(
            context.getString(R.string.conversation_pinned_section),
            header.itemView.findViewById<TextView>(R.id.text_drawer_header).text.toString()
        )

        val pinnedRow = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(pinnedRow, 1)
        assertEquals(
            "pinned",
            pinnedRow.itemView.findViewById<TextView>(R.id.text_drawer_title).text.toString()
        )
        assertEquals(
            View.VISIBLE,
            pinnedRow.itemView.findViewById<View>(R.id.image_pin).visibility
        )
    }

    @Test
    fun `no pinned header when nothing is pinned`() {
        val now = System.currentTimeMillis()
        val adapter = DrawerHistoryAdapter(context, {}, {})
        adapter.submitList(
            listOf(
                conversation("one", now),
                conversation("two", now),
            )
        )

        // One date header + two rows.
        assertEquals(3, adapter.getItemCount())
    }
}
