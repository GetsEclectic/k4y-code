package com.k4y.code.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "return to /code after a page load lands somewhere else" decision.
 *
 * The failure mode being fenced is asymmetric and that shapes every test here: failing to
 * redirect leaves the user on a page they can escape with one menu tap, while redirecting during
 * the login flow means they cannot sign in at all. So the negative assertions are the load-bearing
 * ones - but the first version of this gate passed all of them and still never fired on the one
 * sequence that mattered, so `the real login sequence` below now starts where the app really
 * starts.
 */
class CodeReturnGateTest {

    private val code = "https://claude.ai/code"
    private val session = "https://claude.ai/code/01234567-89ab"

    @Test
    fun `every landing path redirects`() {
        listOf(
            "https://claude.ai",
            "https://claude.ai/",
            "https://claude.ai/new",
            "https://claude.ai/new/",
            "https://claude.ai/new?from=login",
            "https://claude.ai/chats",
            "https://claude.ai/recents",
            "https://claude.ai/projects",
        ).forEach { landing ->
            assertTrue("$landing should redirect", CodeReturnGate().onPageFinished(landing))
        }
    }

    /**
     * The safety constraint, stated as a test. These are the URLs the login flow actually passes
     * through; a gate that fires on any of them locks Ben out of the app.
     */
    @Test
    fun `no auth route redirects`() {
        listOf(
            "https://claude.ai/login",
            "https://claude.ai/login/code",
            "https://claude.ai/login?returnTo=%2Fcode",
            "https://claude.ai/magic-link",
            "https://claude.ai/verify",
            "https://claude.ai/oauth/authorize?client_id=x",
            "https://claude.ai/api/auth/callback",
            "https://claude.ai/onboarding",
        ).forEach { auth ->
            assertFalse("$auth must not redirect", CodeReturnGate().onPageFinished(auth))
        }
    }

    /**
     * The allowlist property itself, checked with a path nobody has thought of. This is what
     * distinguishes an allowlist from a blocklist that happens to enumerate today's auth routes:
     * a route invented tomorrow has to fall through untouched.
     */
    @Test
    fun `an unknown path falls through untouched`() {
        listOf(
            "https://claude.ai/some-route-that-does-not-exist-yet",
            "https://claude.ai/new-device-approval",
            "https://claude.ai/newsletter",
            "https://claude.ai/projects/abc",
            "https://claude.ai/chats/abc",
        ).forEach { unknown ->
            assertFalse("$unknown must not redirect", CodeReturnGate().onPageFinished(unknown))
        }
    }

    @Test
    fun `nothing off claude ai redirects`() {
        listOf(
            "https://appassets.androidplatform.net/code/selftest/code.html",
            "https://claude.ai.evil.example/new",
            "http://claude.ai/new",
            "about:blank",
            null,
        ).forEach { url ->
            assertFalse("$url must not redirect", CodeReturnGate().onPageFinished(url))
        }
    }

    @Test
    fun `a code page never redirects`() {
        assertFalse(CodeReturnGate().onPageFinished(code))
        assertFalse(CodeReturnGate().onPageFinished(session))
    }

    /**
     * THE REGRESSION TEST.
     *
     * Measured off Ben's phone 2026-08-17: the WebView sat on https://claude.ai/new with the gate
     * permanently disarmed, because the app's OWN opening navigation to /code - served to a
     * signed-out visitor, which claude.ai does - had already been recorded as "reached /code".
     *
     * The previous suite modeled this sequence starting at /login and so never saw it. Any future
     * disarm has to survive this exact ordering.
     */
    @Test
    fun `the opening signed-out code load does not suppress the post-login steer`() {
        val gate = CodeReturnGate()
        val fired = listOf(
            code, // the app's own start URL, served signed-out
            "https://claude.ai/login",
            "https://claude.ai/login/code",
            "https://claude.ai/new", // where claude.ai drops you after the email code
        ).map { gate.onPageFinished(it) }

        assertEquals(listOf(false, false, false, true), fired)
    }

    /**
     * Bounded blast radius. A /code that bounced straight back to a landing path must cost a
     * couple of navigations, not an infinite loop.
     */
    @Test
    fun `it gives up after the consecutive steer cap`() {
        val gate = CodeReturnGate()
        val fired = (1..4).map { gate.onPageFinished("https://claude.ai/new") }
        assertEquals(CodeReturnGate.MAX_CONSECUTIVE_STEERS, fired.count { it })
        assertEquals(listOf(true, true, false, false), fired)
    }

    /**
     * ...and the cap is CONSECUTIVE, not a lifetime budget. Landing on /code proves the steer
     * worked, so a later session that drifts off /code is a new episode and gets steered again.
     */
    @Test
    fun `reaching code clears the steer count`() {
        val gate = CodeReturnGate()
        repeat(CodeReturnGate.MAX_CONSECUTIVE_STEERS) { gate.onPageFinished("https://claude.ai/new") }
        assertFalse("cap reached", gate.onPageFinished("https://claude.ai/new"))

        assertFalse(gate.onPageFinished(session))
        assertEquals(0, gate.steerCount)
        assertTrue("a new episode gets its own budget", gate.onPageFinished("https://claude.ai/new"))
    }

    /** A login route in the middle of a bounce also ends the episode. */
    @Test
    fun `an auth route clears the steer count`() {
        val gate = CodeReturnGate()
        repeat(CodeReturnGate.MAX_CONSECUTIVE_STEERS) { gate.onPageFinished("https://claude.ai/new") }
        assertFalse(gate.onPageFinished("https://claude.ai/login"))
        assertEquals(0, gate.steerCount)
    }

    /**
     * claude.ai is a single-page app: once it is running, moving to /new is a history.pushState,
     * which surfaces as doUpdateVisitedHistory and NOT as a page load. That is what protects a
     * deliberate in-app navigation - a mechanism, not a flag, which is why removing the old
     * "already reached /code" disarm did not put deliberate navigation at risk.
     */
    @Test
    fun `a pushState is never a reason to navigate`() {
        val gate = CodeReturnGate()
        gate.noteVisited(session)
        gate.noteVisited("https://claude.ai/new")
        assertEquals("noteVisited must never consume the steer budget", 0, gate.steerCount)
        assertTrue(gate.hasReachedCode)
    }

    @Test
    fun `a pushState into code is remembered`() {
        val gate = CodeReturnGate()
        assertFalse(gate.hasReachedCode)
        gate.noteVisited(session)
        assertTrue(gate.hasReachedCode)
    }

    @Test
    fun `the allowlist is the documented set`() {
        // Pinned because widening it is the one change that can break signing in.
        assertTrue(
            CodeReturnGate.LANDING_PATHS == setOf("", "/", "/new", "/chats", "/recents", "/projects"),
        )
    }
}
