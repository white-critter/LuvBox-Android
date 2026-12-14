package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginRulesTest {
    @Test
    fun theHandleIsReadFromTheLinkThePageGives() {
        // What evaluateJavascript hands back for the page's "/name".
        assertEquals("chobby6911", LoginRules.handle("\"/chobby6911\""))
        assertEquals("A_b9", LoginRules.handle("\"/A_b9\""))
    }

    @Test
    fun anythingElseIsNoHandle() {
        assertNull(LoginRules.handle(null))
        assertNull(LoginRules.handle("null"))          // the page had nothing to say
        assertNull(LoginRules.handle("\"\""))
        assertNull(LoginRules.handle("\"/\""))
        assertNull(LoginRules.handle("\"chobby6911\""))  // not a link of the page
        assertNull(LoginRules.handle("\"/i/flow/login\""))
        assertNull(LoginRules.handle("\"/name with space\""))
        assertNull(LoginRules.handle("\"/" + "a".repeat(16) + "\""))
    }

    @Test
    fun aSignedInPageThatNamesNoAccountIsOpenedAgainOnce() {
        // A login finished inside X's page leaves the page as it was before the login:
        // only a page opened after it says who signed in.
        assertFalse(LoginRules.reload(misses = 1, reloaded = false))
        assertFalse(LoginRules.reload(misses = LoginRules.LOOKS_BEFORE_RELOAD - 1, reloaded = false))
        assertTrue(LoginRules.reload(misses = LoginRules.LOOKS_BEFORE_RELOAD, reloaded = false))
        assertTrue(LoginRules.reload(misses = LoginRules.LOOKS_BEFORE_RELOAD + 2, reloaded = false))
        // Never again for the same account: a page that still names no one is not reloaded in a loop.
        assertFalse(LoginRules.reload(misses = LoginRules.LOOKS_BEFORE_RELOAD, reloaded = true))
        assertFalse(LoginRules.reload(misses = 50, reloaded = true))
    }

    @Test
    fun aNarrowScreenGetsAPageWideEnoughForXsCodeBoxes() {
        // The owner's phone: about 352 wide; X's six code boxes and their gaps take 328 of it
        // and the page keeps 28 on each side, so X's page needs at least 384.
        assertTrue(6 * 48 + 5 * 8 + 2 * 28 <= LoginRules.MIN_PAGE_WIDTH)
        assertEquals(
            "width=400, initial-scale=0.88, minimum-scale=0.88, maximum-scale=0.88, user-scalable=no",
            LoginRules.viewport(352f)
        )
        assertEquals(
            "width=400, initial-scale=0.9, minimum-scale=0.9, maximum-scale=0.9, user-scalable=no",
            LoginRules.viewport(360f)
        )
    }

    @Test
    fun aWideEnoughScreenKeepsXsOwnPage() {
        assertNull(LoginRules.viewport(400f))
        assertNull(LoginRules.viewport(411.4f))
        assertNull(LoginRules.viewport(0f))   // not laid out yet
    }

    @Test
    fun thePageIsToldTheWidthAndKeepsIt() {
        val content = LoginRules.viewport(352f)!!
        val script = LoginRules.viewportScript(content)

        assertTrue(script.contains("'$content'"))
        // Every width setting of the page, not only the first: X's page has two (seen on the emulator).
        assertTrue(script.contains("querySelectorAll('meta[name=\"viewport\"]')"))
        // X's page may write its own back; the script puts this one back again.
        assertTrue(script.contains("MutationObserver"))
    }

    @Test
    fun aScreenThatBecameWideEnoughGivesThePageItsOwnWidthBack() {
        // A narrow phone turned on its side: the page was given a width, and gets its own again.
        val script = LoginRules.viewportScript(null)

        assertTrue(script.endsWith("('')"))
        assertTrue(script.contains("__luvboxOwn"))
    }
}
