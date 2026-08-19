package com.k4y.code.web

import com.k4y.code.script.ScriptAssembler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `/code` predicate: the one rule that decides whether the userscript runs, whether a URL is
 * worth remembering, and whether the app should steer back.
 *
 * Deliberately pure-String: `android.net.Uri` is an unimplemented stub in JVM unit tests, so a
 * predicate written against it could only be checked on a device, and this rule is far too
 * load-bearing to only be exercised by an emulator run.
 */
class UrlPolicyPathTest {

    /**
     * The table from the bug report. `/codex` is the one that matters most: a naive
     * `startsWith("/code")` passes every other row here and silently claims a page the userscript
     * will never run on.
     */
    private val pathTable: List<Pair<String, Boolean>> = listOf(
        "/code" to true,
        "/code/" to true,
        "/code/abc" to true,
        "/code?x=1" to true,
        "/code#y" to true,
        "/codex" to false,
        "/codex/abc" to false,
        "/new" to false,
        "/" to false,
        "" to false,
        "/settings/code" to false,
        "/login" to false,
    )

    @Test
    fun `isCodePath matches exactly the code paths`() {
        pathTable.forEach { (path, expected) ->
            assertEquals("isCodePath(\"$path\")", expected, UrlPolicy.isCodePath(path))
        }
        assertFalse(UrlPolicy.isCodePath(null))
    }

    /**
     * The whole point of a single source of truth. If someone widens the Kotlin predicate and
     * forgets the JS guard - or the reverse - the app and the injected script disagree about what
     * `/code` means, which is exactly the class of bug that produced the blank page.
     *
     * The JS regex source is translated back to a Kotlin one (the only difference is the `\/`
     * escape a JS regex literal requires) and both are run over the same table.
     */
    @Test
    fun `the JS path guard and the Kotlin predicate agree on every path`() {
        val jsSource = UrlPolicy.CODE_PATH_REGEX_JS
        assertTrue("expected a /.../ regex literal, got $jsSource", jsSource.startsWith("/") && jsSource.endsWith("/"))
        val translated = Regex(jsSource.substring(1, jsSource.length - 1).replace("\\/", "/"))

        pathTable.forEach { (path, expected) ->
            assertEquals("kotlin regex on \"$path\"", expected, UrlPolicy.CODE_PATH.containsMatchIn(path))
            assertEquals("js regex on \"$path\"", expected, translated.containsMatchIn(path))
        }
    }

    /**
     * ScriptAssembler must be emitting THIS constant, not a copy of it. Without this the two can
     * still drift: the previous version of the guard carried its own hand-written literal.
     */
    @Test
    fun `the assembled path guard embeds the shared regex`() {
        assertTrue(
            "PATH_GUARD does not contain ${UrlPolicy.CODE_PATH_REGEX_JS}",
            ScriptAssembler.PATH_GUARD.contains(UrlPolicy.CODE_PATH_REGEX_JS),
        )
        assertTrue(
            "the emitted guard must test location.pathname",
            ScriptAssembler.PATH_GUARD.contains("${UrlPolicy.CODE_PATH_REGEX_JS}.test(location.pathname)"),
        )
    }

    @Test
    fun `claudePath extracts the bare path only for https claude ai`() {
        assertEquals("/code", UrlPolicy.claudePath("https://claude.ai/code"))
        assertEquals("/code", UrlPolicy.claudePath("https://claude.ai/code?fresh=1"))
        assertEquals("/code", UrlPolicy.claudePath("https://claude.ai/code#top"))
        assertEquals("/new", UrlPolicy.claudePath("https://claude.ai/new"))
        assertEquals("/", UrlPolicy.claudePath("https://claude.ai"))
        assertEquals("/", UrlPolicy.claudePath("https://claude.ai?x=1"))

        // Not claude.ai. The look-alikes are the reason this is a host equality check and not a
        // `contains("claude.ai")`.
        assertNull(UrlPolicy.claudePath("https://claude.ai.evil.example/code"))
        assertNull(UrlPolicy.claudePath("https://notclaude.ai/code"))
        assertNull(UrlPolicy.claudePath("https://api.claude.ai/code"))
        assertNull(UrlPolicy.claudePath("http://claude.ai/code"))
        assertNull(UrlPolicy.claudePath("https://appassets.androidplatform.net/code/selftest/code.html"))
        assertNull(UrlPolicy.claudePath(null))
        assertNull(UrlPolicy.claudePath("about:blank"))
    }

    @Test
    fun `isCodeUrl combines host and path`() {
        assertTrue(UrlPolicy.isCodeUrl("https://claude.ai/code"))
        assertTrue(UrlPolicy.isCodeUrl("https://claude.ai/code/01234567-89ab"))
        assertTrue(UrlPolicy.isCodeUrl("https://claude.ai/code?x=1"))

        assertFalse(UrlPolicy.isCodeUrl("https://claude.ai/new"))
        assertFalse(UrlPolicy.isCodeUrl("https://claude.ai/login"))
        assertFalse(UrlPolicy.isCodeUrl("https://claude.ai/codex"))
        assertFalse(UrlPolicy.isCodeUrl("https://claude.ai.evil.example/code"))
        // The self-test fixture is served under /code/ on the asset host on purpose (so the
        // guard passes in-page) - but it is not a resume point and not somewhere to steer to.
        assertFalse(UrlPolicy.isCodeUrl("https://appassets.androidplatform.net/code/selftest/code.html"))
        assertFalse(UrlPolicy.isCodeUrl(null))
    }

    @Test
    fun `the code url the app steers to is itself a code url`() {
        assertTrue(UrlPolicy.isCodeUrl(UrlPolicy.CODE_URL))
        assertEquals(UrlPolicy.CODE_URL, WebViewFactory.DEFAULT_URL)
    }
}
