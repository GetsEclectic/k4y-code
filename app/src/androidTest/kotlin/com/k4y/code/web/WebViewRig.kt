package com.k4y.code.web

import android.content.Intent
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import com.k4y.code.MainActivity
import com.k4y.code.account.Account
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue

/**
 * Drives the REAL activity from an instrumentation test.
 *
 * Deliberately thin. Every piece of behaviour under test - the profile binding, the three
 * document-start registrations, the asset loader, the path guard - belongs to the app, not to
 * this file. A rig that constructed its own WebView and registered its own scripts would be
 * measuring the rig, so this one only launches [MainActivity], reaches its WebView, and runs
 * JavaScript in it.
 *
 * The activity is launched in self-test mode, so it opens a bundled asset page through
 * `WebViewAssetLoader` instead of claude.ai. No network, no login, deterministic.
 *
 * `startActivitySync` rather than `ActivityScenario`: [MainActivity] is `singleTask` (it has to
 * be, so a launcher shortcut for the other account reuses the one task instead of stacking a
 * second copy), and ActivityScenario documents itself as supporting only the standard and
 * singleTop launch modes. `startActivitySync` has no such constraint and hands back the real
 * Activity instance directly.
 */
object WebViewRig {

    /** The asset-loader origin, mounted at `/code/` so the userscript's path guard passes. */
    const val SELFTEST_BASE: String = "https://appassets.androidplatform.net/code/selftest/"

    /** The page [withAccount] lands on. */
    const val SELFTEST_PAGE: String = "code.html"

    private const val EVAL_TIMEOUT_SECONDS = 20L
    private const val LOAD_TIMEOUT_MS = 30_000L

    /**
     * Launches the app on [account] in self-test mode, waits for the fixture to finish loading,
     * runs [block] against the live WebView, and finishes the activity afterwards.
     */
    fun <R> withAccount(account: Account, block: (MainActivity, WebView) -> R): R {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .putExtra(EXTRA_ACCOUNT, account.id)
            .putExtra(EXTRA_SELFTEST, "1")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            instrumentation.waitForIdleSync()
            val webView = requireNotNull(activity.webViewForTest()) {
                "MainActivity built no WebView"
            }
            awaitLoaded(webView, SELFTEST_PAGE)
            return block(activity, webView)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    /**
     * Evaluates [js] in [webView] and returns the JSON-encoded result, exactly as
     * `evaluateJavascript` produces it: a string result comes back quoted, a null comes back as
     * the four characters `null`.
     */
    fun eval(webView: WebView, js: String): String {
        val latch = CountDownLatch(1)
        val result = AtomicReference<String?>(null)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            webView.evaluateJavascript(js) { value ->
                result.set(value)
                latch.countDown()
            }
        }
        assertTrue(
            "evaluateJavascript timed out after ${EVAL_TIMEOUT_SECONDS}s: $js",
            latch.await(EVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
        )
        return result.get().orEmpty()
    }

    /**
     * Evaluates [js] as a boolean.
     *
     * Worth having as its own helper: `evaluateJavascript` JSON-encodes its result, so a raw
     * `String(x)` comes back as the six characters `"true"` (quotes included) while a real
     * boolean comes back as `true`. Comparing against the wrong one of those is a test that
     * passes or fails for reasons that have nothing to do with the app.
     */
    fun evalBoolean(webView: WebView, js: String): Boolean =
        when (val raw = eval(webView, "Boolean($js)")) {
            "true" -> true
            "false" -> false
            else -> throw AssertionError("expected a boolean from '$js', got: $raw")
        }

    /** Evaluates [js] and returns its string result with the JSON quoting removed. */
    fun evalString(webView: WebView, js: String): String = unquote(eval(webView, js))

    /** Unquotes an `evaluateJavascript` string result. `null` stays the literal "null". */
    fun unquote(value: String): String =
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value.substring(1, value.length - 1)
                .replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\\\", "\\")
        } else {
            value
        }

    /**
     * Navigates to a bundled fixture under the asset origin and waits for it to finish.
     *
     * Document-start scripts are registered against the origin, so a fixture loaded this way
     * gets the same three scripts, in the same order, that claude.ai/code would.
     */
    fun loadFixture(webView: WebView, fileName: String) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            webView.loadUrl(SELFTEST_BASE + fileName)
        }
        awaitLoaded(webView, fileName)
    }

    /**
     * Loads inline HTML at [baseUrl], which becomes the document's origin.
     *
     * This is the only way to reach a path OUTSIDE `/code/` on the script origin: the asset
     * loader is mounted at `/code/` precisely so real fixtures satisfy the userscript's path
     * guard, which leaves no served path that does not.
     */
    fun loadAt(webView: WebView, baseUrl: String, html: String, expectPathSuffix: String) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
        }
        awaitLoaded(webView, expectPathSuffix)
    }

    /** Polls until `document.readyState` is complete on the expected page. */
    fun awaitLoaded(webView: WebView, expectPathSuffix: String) {
        val deadline = System.currentTimeMillis() + LOAD_TIMEOUT_MS
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            last = unquote(eval(webView, "document.readyState + '|' + location.pathname"))
            if (last.startsWith("complete|") && last.endsWith(expectPathSuffix)) return
            Thread.sleep(POLL_INTERVAL_MS)
        }
        throw AssertionError("page '$expectPathSuffix' never finished loading (last state: $last)")
    }

    private const val POLL_INTERVAL_MS = 100L

    // Mirrors MainActivity's private intent keys. They are private there on purpose (nothing in
    // the app should be reaching for them), and duplicated here rather than widened.
    private const val EXTRA_ACCOUNT = "account"
    private const val EXTRA_SELFTEST = "ccm_selftest"
}
