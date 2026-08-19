package com.k4y.code.web

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
import com.k4y.code.account.Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the injection pipeline end to end, on a real Chromium, without a network or a login.
 *
 * Two things are being established, and they are separate:
 *
 *  1. **Timing.** The scripts run BEFORE the page's own inline script. The userscript's
 *     `@run-at document-start` is load-bearing - it installs capture-phase listeners and a
 *     viewport patch that are useless once the app's own handlers are bound - so "the script
 *     ran" is not enough, it has to have run first. The fixture records
 *     `typeof GM_addStyle === 'function'` at parse time into `window.__seenShim`, which is a
 *     fact about ordering that cannot be reconstructed after the fact.
 *
 *  2. **Size.** The wrapped userscript is ~212KB, and `addDocumentStartJavaScript` carries it
 *     across a Binder transaction whose practical budget is around 1MB shared with everything
 *     else in flight. A payload that got silently dropped would look exactly like a script that
 *     did not run, so `window.__ccmInject` is read back as direct evidence the whole thing was
 *     delivered and executed.
 */
@RunWith(AndroidJUnit4::class)
class DocumentStartInjectionTest {

    @Before
    fun requireDocumentStartScript() {
        assumeTrue(
            "system WebView has no DOCUMENT_START_SCRIPT support",
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
        )
    }

    @Test
    fun theShimIsInstalledBeforeThePagesOwnScriptRuns() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            assertTrue(
                "the fixture's parse-time script did not see GM_addStyle, so the prelude did " +
                    "not run at document-start",
                WebViewRig.evalBoolean(webView, "window.__seenShim === true"),
            )
        }
    }

    @Test
    fun theFullUserscriptPayloadIsDeliveredAndRuns() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            // The path guard sets this on both branches, so its presence proves the 212KB
            // payload arrived and executed; its `ran` field proves the guard let it through.
            assertEquals(
                "window.__ccmInject is missing - the wrapped userscript never executed (most " +
                    "likely the payload did not survive the Binder transaction)",
                "object",
                WebViewRig.evalString(webView, "typeof window.__ccmInject"),
            )
            assertTrue(
                "the path guard blocked the userscript on the self-test page",
                WebViewRig.evalBoolean(webView, "window.__ccmInject.ran === true"),
            )

            // The marker is the third script, and it only reports ok=true if the userscript got
            // as far as its own top-level GM_addStyle call. That is the strongest available
            // "the script really ran" signal short of driving the claude.ai UI.
            assertEquals(
                "object",
                WebViewRig.evalString(webView, "typeof window.__ccmMarker"),
            )
            assertTrue(
                "the userscript never reached its top-level GM_addStyle call",
                WebViewRig.evalBoolean(webView, "window.__ccmMarker.ok === true"),
            )
            assertTrue(
                "the marker did not carry a real version",
                WebViewRig.evalString(webView, "window.__ccmMarker.version")
                    .matches(Regex("""\d+(\.\d+)+""")),
            )
        }
    }

    /**
     * NEGATIVE CASE, and the reason the wrapper exists at all.
     *
     * `addDocumentStartJavaScript`'s `allowedOriginRules` is origin-granular, so it cannot
     * express the userscript's own `https://claude.ai/code*` match. Without the path guard the
     * 212KB script - a stylesheet plus a pile of capture-phase listeners built for one screen -
     * would run on every page of the origin: the chat app, settings, the login flow.
     *
     * The POSITIVE CONTROL is inside this same test rather than in a sibling: on this same
     * navigation the prelude, which carries no path guard, must still be present. That is what
     * separates "the guard blocked the userscript" from "nothing was injected here at all",
     * which would otherwise be an indistinguishable false pass.
     */
    @Test
    fun theUserscriptDoesNotRunOutsideSlashCode() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            WebViewRig.loadAt(
                webView,
                baseUrl = "https://appassets.androidplatform.net/settings/profile.html",
                html = "<!doctype html><html><body><div id=\"target\">x</div></body></html>",
                expectPathSuffix = "/settings/profile.html",
            )

            assertEquals(
                "the prelude did not run on this navigation, so this test proves nothing about " +
                    "the path guard",
                "function",
                WebViewRig.evalString(webView, "typeof window.GM_addStyle"),
            )

            assertFalse(
                "the wrapped userscript ran outside /code - the path guard is not holding",
                WebViewRig.evalBoolean(webView, "window.__ccmInject.ran === true"),
            )
            assertEquals(
                "path",
                WebViewRig.evalString(webView, "window.__ccmInject.reason"),
            )
            assertEquals(
                "the userscript's stylesheet was installed outside /code",
                "undefined",
                WebViewRig.evalString(webView, "typeof window.__ccmStyleEl"),
            )
        }
    }
}
