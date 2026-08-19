package com.k4y.code.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The persistence rule.
 *
 * The shipped bug was one `if`: the activity persisted any `https://claude.ai/` URL, so the
 * post-login `/new` landing became the stored resume point and every subsequent launch reopened
 * the one page the userscript will not run on.
 */
class ResumePointTest {

    private val goodSession = "https://claude.ai/code/01234567-89ab-cdef"

    @Test
    fun `a code url becomes the stored resume point`() {
        assertEquals(goodSession, ResumePoint.next(stored = null, current = goodSession))
        assertEquals(
            "https://claude.ai/code",
            ResumePoint.next(stored = goodSession, current = "https://claude.ai/code"),
        )
    }

    /**
     * The regression fence. `/new` is where the email-code login lands, and it must not be able
     * to displace a working resume point.
     */
    @Test
    fun `a non-code url never overwrites a stored code url`() {
        listOf(
            "https://claude.ai/new",
            "https://claude.ai/login",
            "https://claude.ai/login/code",
            "https://claude.ai/oauth/callback?code=abc",
            "https://claude.ai/",
            "https://claude.ai/settings/profile",
            "https://claude.ai/codex",
            "https://appassets.androidplatform.net/code/selftest/code.html",
            "about:blank",
        ).forEach { bad ->
            assertEquals(
                "$bad must leave the stored resume point alone",
                goodSession,
                ResumePoint.next(stored = goodSession, current = bad),
            )
        }
    }

    /**
     * Not the same assertion as above: "leave it alone" has to include the null case too. An
     * implementation that returned null for a bad URL would pass the test above and still wipe
     * the store on every trip through the login flow.
     */
    @Test
    fun `a transient login trip does not clear an absent or present resume point`() {
        assertNull(ResumePoint.next(stored = null, current = "https://claude.ai/login"))
        assertNull(ResumePoint.next(stored = null, current = null))
        assertEquals(goodSession, ResumePoint.next(stored = goodSession, current = null))
    }

    @Test
    fun `startUrl heals a bad value left behind by an older build`() {
        // Exactly what was read off Ben's phone: <string name="last_url_a">https://claude.ai/new</string>
        assertEquals(UrlPolicy.CODE_URL, ResumePoint.startUrl("https://claude.ai/new"))
        assertEquals(UrlPolicy.CODE_URL, ResumePoint.startUrl(null))
        assertEquals(UrlPolicy.CODE_URL, ResumePoint.startUrl(""))
        assertEquals(UrlPolicy.CODE_URL, ResumePoint.startUrl("https://claude.ai/codex"))
        assertEquals(goodSession, ResumePoint.startUrl(goodSession))
    }
}
