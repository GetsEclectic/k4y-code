package com.k4y.code.web

import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k4y.code.account.Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `GM_addStyle` is the entire Greasemonkey API surface the userscript needs, and it is called
 * unguarded at top level. If the shim is missing, or returns something without `.remove()`, the
 * userscript throws at document-start and none of its modules ever run.
 *
 * Both CSS delivery paths are exercised, because the interesting one is invisible in normal
 * operation: under a `style-src 'none'` policy the injected `<style>` element is blocked and
 * the shim has to fall back to a constructed `CSSStyleSheet` on `document.adoptedStyleSheets`.
 *
 * The assertion in both cases is a COMPUTED STYLE, not the presence of an element. "A style tag
 * exists" would pass in exactly the case that is broken. Colors are compared against the value
 * the page had a moment earlier rather than against a hard-coded default, so a WebView that
 * renders the fixture differently does not turn into a false failure.
 */
@RunWith(AndroidJUnit4::class)
class GmShimTest {

    @Test
    fun cssAppliesOnANormalPage() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            WebViewRig.loadFixture(webView, "plain.html")

            assertShimPresent(webView)
            assertTrue(
                "the page's own inline script did not see GM_addStyle at parse time",
                WebViewRig.evalBoolean(webView, "window.__seenShim === true"),
            )

            val before = computedColor(webView)
            assertNotEquals("fixture already has the probe color", TARGET_COLOR_A, before)

            assertEquals(
                "GM_addStyle must return a handle with .remove() synchronously",
                "function",
                WebViewRig.evalString(
                    webView,
                    "(function(){ window.__probe = GM_addStyle('#target{color:$TARGET_COLOR_A}');" +
                        " return typeof window.__probe.remove; })()",
                ),
            )

            assertEquals(
                "GM_addStyle did not change the computed style on a normal page",
                TARGET_COLOR_A,
                computedColor(webView),
            )

            // .remove() really undoes it - the userscript calls this for its ccmCss bisect.
            WebViewRig.eval(webView, "window.__probe.remove(); 'done'")
            assertEquals("remove() left the stylesheet applied", before, computedColor(webView))
        }
    }

    @Test
    fun cssAppliesUnderAStyleSrcNonePolicy() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            WebViewRig.loadFixture(webView, "csp.html")

            assertShimPresent(webView)
            val before = computedColor(webView)
            assertNotEquals("fixture already has the probe color", TARGET_COLOR_B, before)

            WebViewRig.eval(
                webView,
                "window.__probe = GM_addStyle('#target{color:$TARGET_COLOR_B}'); 'done'",
            )

            // POSITIVE CONTROL for the fallback path: the <style> element must actually have
            // been blocked. If the fixture's CSP ever stops biting, el.sheet becomes non-null,
            // the normal path carries the CSS, and this test would silently stop covering the
            // thing it exists to cover.
            assertTrue(
                "the CSP fixture did not block the <style> element, so the adoptedStyleSheets " +
                    "fallback was never exercised",
                WebViewRig.evalBoolean(webView, "window.__probe.element.sheet === null"),
            )

            assertEquals(
                "GM_addStyle did not fall back to adoptedStyleSheets under style-src 'none'",
                TARGET_COLOR_B,
                computedColor(webView),
            )

            WebViewRig.eval(webView, "window.__probe.remove(); 'done'")
            assertEquals(
                "remove() did not detach the adopted stylesheet",
                before,
                computedColor(webView),
            )
        }
    }

    private fun assertShimPresent(webView: WebView) {
        assertEquals(
            "function",
            WebViewRig.evalString(webView, "typeof window.GM_addStyle"),
        )

        // The one GM function that must NOT exist. The userscript's telemetry module is gated
        // on `typeof GM_xmlhttpRequest !== 'function'`, so defining even a no-op stub would
        // walk it past its own guard.
        assertEquals(
            "GM_xmlhttpRequest must not be defined - see the prelude's comment",
            "undefined",
            WebViewRig.evalString(webView, "typeof window.GM_xmlhttpRequest"),
        )

        assertTrue(
            "fixture is not under /code/, so the userscript's path guard would have skipped it",
            WebViewRig.evalString(webView, "location.pathname").startsWith("/code/"),
        )
    }

    private fun computedColor(webView: WebView): String =
        WebViewRig.evalString(
            webView,
            "getComputedStyle(document.getElementById('target')).color",
        )

    private companion object {
        // Deliberately odd colors: nothing on the fixture or in the userscript's own stylesheet
        // would produce these by accident, so a match is proof the injected CSS is what applied.
        const val TARGET_COLOR_A = "rgb(1, 2, 3)"
        const val TARGET_COLOR_B = "rgb(4, 5, 6)"
    }
}
