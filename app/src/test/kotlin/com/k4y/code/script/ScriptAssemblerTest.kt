package com.k4y.code.script

import com.k4y.code.TestAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptAssemblerTest {

    private val bundled: String by lazy { TestAssets.text("claude-code-mobile.user.js") }
    private val prelude: String by lazy { TestAssets.text("ccm-gm-shim.js") }
    private val marker: String by lazy { TestAssets.text("ccm-marker.js") }
    private val accountEmail: String by lazy { TestAssets.text("ccm-account-email.js") }
    private val menuButton: String by lazy { TestAssets.text("ccm-menu-button.js") }

    @Test
    fun `wrapping starts with the path guard and ends with the closer`() {
        val wrapped = ScriptAssembler.wrap("console.log('x');")
        assertTrue(wrapped.startsWith(ScriptAssembler.PATH_GUARD))
        assertTrue(wrapped.endsWith(ScriptAssembler.CLOSER))
    }

    /**
     * The userscript is emitted byte for byte. Anything else - a trim, a re-indent, a line
     * ending rewrite - risks changing behaviour inside 212KB of code nobody is going to
     * re-review, so the wrapper is strictly a prefix and a suffix.
     */
    @Test
    fun `the userscript body survives byte for byte`() {
        val wrapped = ScriptAssembler.wrap(bundled)
        val inner = wrapped
            .removePrefix(ScriptAssembler.PATH_GUARD)
            .removeSuffix(ScriptAssembler.CLOSER)
        assertEquals(bundled, inner)
        assertEquals(
            bundled.toByteArray(Charsets.UTF_8).size,
            inner.toByteArray(Charsets.UTF_8).size,
        )
    }

    /**
     * The closer's leading newline is load-bearing. If the userscript's last line is ever a
     * `//` comment, a closer glued straight onto it would be swallowed by that comment and the
     * whole 212KB script would be a syntax error at document-start, with no error anyone would
     * see except a page that quietly looks unstyled.
     */
    @Test
    fun `a trailing line comment cannot eat the closer`() {
        val script = "var a = 1;\n// a trailing line comment with no newline after it"
        val wrapped = ScriptAssembler.wrap(script)
        assertTrue(wrapped.endsWith("\n})();"))
        val lastLine = wrapped.lines().last()
        assertEquals("})();", lastLine)
        assertFalse("the closer must not share a line with a // comment", lastLine.contains("//"))
    }

    // A "does the wrapped script actually parse" test is deliberately absent from the JVM
    // suite: the build runs on JDK 17, which ships no JavaScript engine, so the test could
    // only ever silently skip and would read as coverage it does not provide. Real parse
    // proof comes from DocumentStartInjectionTest, which runs the assembled script in
    // Chromium on a device and reads back window.__ccmInject.

    @Test
    fun `the path guard only lets slash-code through`() {
        // Not a JS engine test: assert the same regex the guard embeds, so the two cannot drift
        // without this failing.
        val guard = Regex("""^/code(/|$|\?|#)""")
        assertTrue(guard.containsMatchIn("/code"))
        assertTrue(guard.containsMatchIn("/code/"))
        assertTrue(guard.containsMatchIn("/code/session/abc"))
        assertFalse(guard.containsMatchIn("/"))
        assertFalse(guard.containsMatchIn("/chat"))
        assertFalse(guard.containsMatchIn("/codex"))
        assertFalse(guard.containsMatchIn("/settings/code"))

        // And the constant really does carry that regex.
        assertTrue(ScriptAssembler.PATH_GUARD.contains("""/^\/code(\/|$|\?|#)/"""))
    }

    @Test
    fun `the path guard sets the inject flag on both branches`() {
        assertEquals(
            2,
            Regex("window\\.__ccmInject").findAll(ScriptAssembler.PATH_GUARD).count(),
        )
    }

    @Test
    fun `the prelude carries its flags placeholder and the marker its version placeholder`() {
        assertTrue(prelude.contains(ScriptAssembler.FLAGS_PLACEHOLDER))
        assertTrue(marker.contains(ScriptAssembler.VERSION_PLACEHOLDER))
    }

    @Test
    fun `substitution replaces every placeholder`() {
        val rendered = ScriptAssembler.prelude(prelude, """{"ccmZoom":false}""")
        assertFalse(rendered.contains(ScriptAssembler.FLAGS_PLACEHOLDER))
        assertTrue(rendered.contains("""{"ccmZoom":false}"""))

        val stamped = ScriptAssembler.marker(marker, "1.133.0")
        assertFalse(stamped.contains(ScriptAssembler.VERSION_PLACEHOLDER))
        assertTrue(stamped.contains("1.133.0"))
    }

    /**
     * The prelude must not define GM_xmlhttpRequest. The userscript's telemetry module guards
     * on its presence, so a no-op stub is strictly worse than nothing: it would wave the module
     * past its own guard and into a call that silently never completes.
     */
    @Test
    fun `the prelude defines GM_addStyle and nothing else from the GM API`() {
        assertTrue(prelude.contains("GM_addStyle"))
        val defined = Regex("""(?:window\.|var |let |const |function )\s*(GM_\w+)""")
            .findAll(prelude)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(setOf("GM_addStyle"), defined)
        assertFalse(
            "GM_xmlhttpRequest must never be defined - see the prelude's own comment",
            prelude.contains("GM_xmlhttpRequest ="),
        )
    }

    /**
     * The userscript calls GM_addStyle unguarded at top level and later calls `.remove()` on
     * what it returned, so the shim has to hand back a real handle synchronously.
     */
    @Test
    fun `the bundled userscript still uses GM_addStyle the way the shim assumes`() {
        assertTrue("GM_addStyle call disappeared from the userscript", bundled.contains("GM_addStyle("))
    }

    @Test
    fun `assemble returns prelude, userscript, marker, account email, then the menu button`() {
        val scripts = assembleAll()
        assertEquals(5, scripts.size)
        assertEquals(ScriptAssembler.prelude(prelude, "{}"), scripts[0])
        assertEquals(ScriptAssembler.wrap(bundled), scripts[1])
        assertEquals(ScriptAssembler.marker(marker, "1.133.0"), scripts[2])
        assertEquals(accountEmail, scripts[3])
        assertEquals(ScriptAssembler.menuButton(menuButton, "#D97757", "K4y Code menu"), scripts[4])
    }

    /**
     * The resolver is passed through verbatim, so a placeholder left in it would reach the page
     * as literal `%%...%%` text and read as a broken script rather than as a missing substitution.
     */
    @Test
    fun `the account email resolver carries no placeholders to substitute`() {
        assertFalse(accountEmail.contains("%%"))
    }

    /**
     * Same contract as the menu button: the resolver's only way back into the app is the
     * JavaScript interface the app registers, and a rename on either side leaves a script that
     * runs, logs `found=true`, and changes nothing anyone can see.
     */
    @Test
    fun `the account email resolver calls the bridge the app actually registers`() {
        assertTrue(accountEmail.contains("'${com.k4y.code.web.MenuBridge.NAME}'"))
        assertTrue(accountEmail.contains("reportAccountEmail"))
    }

    /**
     * The button mounts into the row the userscript restyles, so it has to run after it. Ordering
     * is the only thing `addDocumentStartJavaScript` gives us here, which makes this list the
     * execution order and worth pinning rather than assuming.
     */
    @Test
    fun `the menu button runs after the userscript, never before`() {
        val scripts = assembleAll()
        assertTrue(
            scripts.indexOf(ScriptAssembler.wrap(bundled)) <
                scripts.indexOf(ScriptAssembler.menuButton(menuButton, "#D97757", "K4y Code menu")),
        )
    }

    @Test
    fun `the menu button asset carries every placeholder and substitution clears them all`() {
        assertTrue(menuButton.contains(ScriptAssembler.CODE_PATH_REGEX_PLACEHOLDER))
        assertTrue(menuButton.contains(ScriptAssembler.ACCENT_PLACEHOLDER))
        assertTrue(menuButton.contains(ScriptAssembler.LABEL_PLACEHOLDER))

        val rendered = ScriptAssembler.menuButton(menuButton, "#6C6CE5", "K4y Code menu")
        assertFalse(rendered.contains("%%"))
        assertTrue(rendered.contains("#6C6CE5"))
        assertTrue(rendered.contains("K4y Code menu"))
        // The one definition of the /code rule reaches the page rather than a hand-copied twin.
        assertTrue(rendered.contains("""/^\/code(\/|$|\?|#)/"""))
    }

    /**
     * The button calls `window.K4yCode`, which is [com.k4y.code.web.MenuBridge.NAME] registered
     * through `addJavascriptInterface`. A rename on either side would leave a button that mounts,
     * looks right, and does nothing at all when tapped - the exact failure mode the last two menu
     * placements shipped, so it gets a test rather than a comment.
     */
    @Test
    fun `the menu button calls the bridge the app actually registers`() {
        assertTrue(menuButton.contains("window.${com.k4y.code.web.MenuBridge.NAME}"))
        assertTrue(menuButton.contains("openMenu"))
        assertTrue(menuButton.contains("setWebMenuMounted"))
    }

    /**
     * The model selector IS the DOM hook. claude.ai's class names are hashed and rotate between
     * builds, so the button has to find its slot by something the product shows the user - and the
     * model name is the only such thing in that row with a stable name. It used to hook the four
     * permission-mode labels instead, and that is exactly what broke: versionCode 16 knew only
     * "Auto mode", Ben's row rendered "Auto", the button never mounted.
     *
     * Losing any of these names silently narrows where the button can mount, which looks like
     * nothing at build time and like a missing menu on a phone.
     */
    @Test
    fun `the menu button hooks every model family by name`() {
        listOf("opus", "sonnet", "haiku", "fable", "mythos").forEach { family ->
            assertTrue("model family $family is no longer a hook", menuButton.contains(family))
        }
    }

    private fun assembleAll(): List<String> = ScriptAssembler.assemble(
        preludeTemplate = prelude,
        userscript = bundled,
        markerTemplate = marker,
        accountEmailScript = accountEmail,
        menuButtonTemplate = menuButton,
        flagsJson = "{}",
        version = "1.133.0",
        accentCss = "#D97757",
        menuLabel = "K4y Code menu",
    )

    @Test
    fun `flagsJson renders a JSON object literal in map order`() {
        assertEquals("{}", ScriptAssembler.flagsJson(emptyMap()))
        assertEquals(
            """{"ccmZoom":true,"ccmSteer":false}""",
            ScriptAssembler.flagsJson(linkedMapOf("ccmZoom" to true, "ccmSteer" to false)),
        )
    }
}
