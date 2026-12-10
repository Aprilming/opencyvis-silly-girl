package ai.sillygirl.browser

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserBookmarkStoreTest {

    private lateinit var store: BrowserBookmarkStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "browser_bookmarks.json").delete()
        store = BrowserBookmarkStore(context)
    }

    @Test
    fun addDeduplicateAndRemoveBookmarks() {
        store.add("https://www.baidu.com", "Baidu")
        store.add("https://www.baidu.com", "百度")
        assertEquals(1, store.all().size)
        assertEquals("百度", store.all()[0].title)
        assertTrue(store.isBookmarked("https://www.baidu.com"))

        assertTrue(store.removeByUrl("https://www.baidu.com"))
        assertFalse(store.isBookmarked("https://www.baidu.com"))
        assertTrue(store.all().isEmpty())
    }
}
