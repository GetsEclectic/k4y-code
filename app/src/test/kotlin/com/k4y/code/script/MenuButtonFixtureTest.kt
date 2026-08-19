package com.k4y.code.script

import com.k4y.code.TestAssets
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The self-test fixture is the ONLY place the menu button is exercised end to end.
 *
 * The emulator's live page is the logged-out `/login` screen, which has no composer and therefore
 * no control row to mount into, so `assets/selftest/code.html` stands in for claude.ai/code's
 * bottom row. That makes the fixture load-bearing: if its mock mode control ever stops matching
 * what `ccm-menu-button.js` looks for, the gate keeps passing while proving nothing - which is
 * exactly how the previous two menu placements reached Ben's phone broken.
 *
 * So this pins the fixture to the script, in the one direction that can rot silently.
 */
class MenuButtonFixtureTest {

    private val fixture: String by lazy { TestAssets.text("selftest/code.html") }
    private val nodock: String by lazy { TestAssets.text("selftest/nodock.html") }
    private val script: String by lazy { TestAssets.text("ccm-menu-button.js") }

    /**
     * The script's own model pattern, compiled from the script rather than restated here.
     *
     * A copy would let the two drift in exactly the way this test exists to prevent. The literal
     * is plain JS regex syntax that Kotlin's engine accepts unchanged.
     */
    private fun modelPattern(): Regex {
        val source = Regex("""var MODEL_TEXT = /(.*)/i;""").find(script)?.groupValues?.get(1)
        assertTrue("could not read MODEL_TEXT out of the script", source != null)
        return Regex(source!!, RegexOption.IGNORE_CASE)
    }

    /** Every button's text in `html`, in document order. Good enough for these hand-written pages. */
    private fun buttonTexts(html: String): List<String> =
        Regex("""<button\b[^>]*>(.*?)</button>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(rendered(html))
            .map { it.groupValues[1].replace(Regex("<[^>]*>"), "").trim() }
            .toList()

    /**
     * The fixture with HTML comments removed, which is what the script can actually see.
     *
     * `ccm-menu-button.js` walks elements and reads `textContent`; a comment node is neither, so it
     * can never mount a button. Scanning the raw file conflated the two and failed on nodock.html's
     * own explanation of the rule it was documenting - the check has to look at what renders.
     */
    private fun rendered(html: String): String =
        html.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    @Test
    fun `the fixture's mock row carries a model control the script actually hooks`() {
        val model = modelPattern()
        val texts = buttonTexts(fixture)
        assertTrue(
            "none of the fixture's buttons $texts match $model, so the button can never mount",
            texts.any { model.matches(it) },
        )
    }

    /**
     * The hook is structural, and it has to stay that way.
     *
     * versionCode 16 matched the permission mode by its label and reached Ben's phone dead: his
     * row renders the short form "Auto", the script only knew "Auto mode", nothing matched and the
     * fallback pill came back. Widening the list is the wrong repair - "Auto" and "Plan" are short
     * enough for a span of conversation text to equal one, which mounts the menu in the middle of
     * the transcript. So a mode-vocabulary list reappearing in this script is itself the defect.
     */
    @Test
    fun `the script names no permission-mode vocabulary, because that is what broke`() {
        // Comments are stripped first, for the same reason the HTML scan strips them: a comment
        // cannot hook anything. The script's own account of why the labels were removed names
        // them, and that explanation is worth keeping - it is the only place a future reader
        // learns why widening the list is the wrong repair.
        val code = script
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""^\s*//.*$""", RegexOption.MULTILINE), "")
        listOf("Accept edits", "Plan mode", "Auto mode", "Ask every time", "MODE_LABELS").forEach {
            assertFalse(
                "'$it' is back in ccm-menu-button.js - the mode control must be located by " +
                    "position relative to the model, never by what claude.ai calls it",
                code.contains(it),
            )
        }
    }

    /**
     * "Between the mode and the model" only equals "before the model group" while something else
     * sits to the left of that group. Drop the mock mode control and the fixture would still show
     * a mounted button, in a row where the placement means nothing.
     */
    @Test
    fun `the fixture keeps a non-model control left of the model group`() {
        val model = modelPattern()
        val effort = Regex("""^(low|medium|high|xhigh|max)$""", RegexOption.IGNORE_CASE)
        val texts = buttonTexts(fixture)
        assertTrue(
            "the fixture has no control the script must NOT mistake for the model group: $texts",
            texts.any { it.isNotEmpty() && !model.matches(it) && !effort.matches(it) },
        )
    }

    @Test
    fun `the fixture drives the button and reports where it landed`() {
        assertTrue(fixture.contains("k4y-menu-button"))
        assertTrue("the fixture must click the button, not just look for it", fixture.contains(".click()"))
        assertTrue(fixture.contains("CCM_SELFTEST_MENU"))
        // between= is the placement assertion the gate reads. Presence alone would pass with the
        // button mounted anywhere in the row, including the wrong side of the model selector.
        assertTrue(fixture.contains("between="))
    }

    /**
     * The dock-free fixture is the ONLY way the native pill gets exercised, and it works by
     * *absence*: no model control means the injected button stands down and the pill takes over. A
     * stray "Opus 5" added to that page later would mount the button, hide the pill, and turn the
     * probe's pill assertion back into the false FAIL this whole pair exists to remove (measured
     * on versionCode 14, before nodock.html existed).
     */
    @Test
    fun `the dock-free fixture contains no model control, so the pill is what renders there`() {
        val model = modelPattern()
        buttonTexts(nodock).forEach { text ->
            assertFalse(
                "nodock.html renders '$text', which the script reads as a model selector, so the " +
                    "injected button would mount there and suppress the pill this fixture tests",
                model.matches(text),
            )
        }
    }

    @Test
    fun `the dock-free fixture reports whether the button mounted, so absence is positive evidence`() {
        assertTrue(nodock.contains("CCM_SELFTEST_NODOCK"))
        assertTrue(nodock.contains("k4y-menu-button"))
        // Both fixtures must sit under /code/ or the wrapped userscript's path guard blocks the
        // whole pipeline and neither entry point exists to test.
        assertTrue(nodock.contains("ccm-selftest-title"))
    }

    @Test
    fun `the fixture keeps a model control after the mode control for the button to land between`() {
        val modeAt = fixture.indexOf("ccm-mock-mode")
        val modelAt = fixture.indexOf("ccm-mock-model")
        assertTrue("both mock controls must exist", modeAt > 0 && modelAt > 0)
        assertTrue("the model control must follow the mode control", modeAt < modelAt)
    }
}
