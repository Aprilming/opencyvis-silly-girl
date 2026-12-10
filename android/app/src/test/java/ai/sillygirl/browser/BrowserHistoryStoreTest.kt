package ai.sillygirl.browser

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserHistoryStoreTest {

    private lateinit var context: Context
    private lateinit var store: BrowserHistoryStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "browser_history.json").delete()
        store = BrowserHistoryStore(context)
    }

    @Test
    fun recordsAndDeduplicatesConsecutiveUrls() {
        val now = 1_700_000_000_000L
        store.record("https://example.com", "", now)
        store.record("https://example.com", "Example Domain", now + 1000)
        store.record("https://openai.com", "OpenAI", now + 2000)

        val entries = store.allEntries(now + 3000)
        assertEquals(2, entries.size)
        assertEquals("https://openai.com", entries[0].url)
        assertEquals("https://example.com", entries[1].url)
        assertEquals("Example Domain", entries[1].title)
    }

    @Test
    fun ignoresBlankAndNonHttpUrls() {
        val now = 1_700_000_000_000L
        store.record("", "Empty", now)
        store.record("about:blank", "Blank", now)
        store.record("javascript:void(0)", "JS", now)

        assertTrue(store.allEntries(now).isEmpty())
    }

    @Test
    fun prunesEntriesOlderThanSevenDays() {
        val now = 1_700_000_000_000L
        val eightDaysAgo = now - 8L * 24 * 60 * 60 * 1000
        store.record("https://old.example.com", "Old", eightDaysAgo)
        store.record("https://new.example.com", "New", now)

        val entries = store.allEntries(now)
        assertEquals(1, entries.size)
        assertEquals("https://new.example.com", entries[0].url)
    }

    @Test
    fun clearAllRemovesAllEntries() {
        val now = 1_700_000_000_000L
        store.record("https://example.com", "Example", now)
        store.clearAll()
        assertTrue(store.allEntries(now).isEmpty())
    }
}
