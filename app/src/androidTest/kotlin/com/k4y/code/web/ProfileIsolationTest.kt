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
 * The test the whole app hangs on.
 *
 * K4y Code exists to keep two claude.ai subscriptions signed in at once. If the two accounts
 * share one storage partition, signing into the second silently signs out of the first, and the
 * failure is invisible until Ben is mid-session. Nothing else in this suite matters if this
 * does not hold.
 *
 * Isolation is checked at the SAME ORIGIN in both accounts, because same-origin is exactly the
 * case where a shared partition and an isolated one look identical from the page's side.
 */
@RunWith(AndroidJUnit4::class)
class ProfileIsolationTest {

    @Before
    fun requireMultiProfile() {
        // An absent feature is neither a pass nor a failure: it is a device that cannot run
        // this app's headline feature at all, and the app degrades to one account by design.
        assumeTrue(
            "system WebView has no MULTI_PROFILE support - update Android System WebView",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
        )
    }

    @Test
    fun localStorageIsNotSharedBetweenAccounts() {
        // Account A writes.
        WebViewRig.withAccount(Account.A) { activity, webView ->
            assertEquals(Account.A, activity.accountForTest())
            WebViewRig.eval(webView, "localStorage.setItem('$PROBE_KEY', 'from-A'); 'done'")
            assertEquals(
                "from-A",
                WebViewRig.evalString(webView, "localStorage.getItem('$PROBE_KEY')"),
            )
        }

        // Account B must not see it, and writes its own value at the same key and origin.
        WebViewRig.withAccount(Account.B) { activity, webView ->
            assertEquals(
                "account B fell back to account A - multi-profile binding failed",
                Account.B,
                activity.accountForTest(),
            )
            assertEquals(
                "account B can read account A's localStorage - the profiles are NOT isolated",
                "null",
                WebViewRig.eval(webView, "localStorage.getItem('$PROBE_KEY')"),
            )
            WebViewRig.eval(webView, "localStorage.setItem('$PROBE_KEY', 'from-B'); 'done'")
        }

        // And account A still sees its own value, unclobbered.
        WebViewRig.withAccount(Account.A) { _, webView ->
            assertEquals(
                "account B's write landed in account A's storage",
                "from-A",
                WebViewRig.evalString(webView, "localStorage.getItem('$PROBE_KEY')"),
            )
        }
    }

    @Test
    fun cookiesAreNotSharedBetweenAccounts() {
        WebViewRig.withAccount(Account.A) { _, webView ->
            WebViewRig.eval(webView, "document.cookie = '$PROBE_KEY=A; path=/'; 'done'")
            // Positive control: the write has to have landed in A's own jar, or the assertion
            // in the next block would pass for the wrong reason.
            assertTrue(
                "account A could not set a cookie at all, so the isolation check below is void",
                WebViewRig.evalString(webView, "document.cookie").contains("$PROBE_KEY=A"),
            )
        }

        WebViewRig.withAccount(Account.B) { _, webView ->
            val cookies = WebViewRig.evalString(webView, "document.cookie")
            assertFalse(
                "account B can read account A's cookies - the cookie jars are NOT isolated " +
                    "(saw: $cookies)",
                cookies.contains("$PROBE_KEY=A"),
            )
        }
    }

    private companion object {
        const val PROBE_KEY = "k4y_probe"
    }
}
