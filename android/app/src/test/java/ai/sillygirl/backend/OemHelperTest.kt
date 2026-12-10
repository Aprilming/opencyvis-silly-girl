package ai.sillygirl.backend

import org.junit.Assert.assertTrue
import org.junit.Test

class OemHelperTest {

    @Test
    fun `getAutoStartComponentCandidates returns candidates for major OEMs`() {
        assertTrue(OemHelper.getAutoStartComponentCandidates("Xiaomi").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("Redmi").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("OPPO").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("OnePlus").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("vivo").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("HUAWEI").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("HONOR").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("samsung").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("Meizu").isNotEmpty())
        assertTrue(OemHelper.getAutoStartComponentCandidates("Google").isEmpty())
    }
}
