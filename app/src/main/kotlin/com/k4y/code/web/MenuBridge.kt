package com.k4y.code.web

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import com.k4y.code.account.AccountEmail

/**
 * The one channel from the page to the app: the injected menu button calls in here.
 *
 * ## Why exposing an interface at all is acceptable
 *
 * `addJavascriptInterface` is genuinely dangerous in general - it hands every page loaded in the
 * WebView a callable native object, and history is full of interfaces that leaked file access or
 * reflection. What makes it safe here is the surface, not the origin check: [openMenu] opens a
 * local dropdown the user could open anyway, [setWebMenuMounted] sets one boolean that decides
 * whether the app draws its own fallback handle, and [reportAccountEmail] sets one short display
 * string. None of them reads anything, none returns anything, and none can be made to reach a
 * file, a credential or another account's profile. A hostile page's best available attack is
 * showing the user their own menu, or mislabelling one of its items.
 *
 * [reportAccountEmail] is the only one that carries data INTO the app, so it is fenced twice:
 * `AccountEmail.sanitize` bounds and shapes the value here, and the activity additionally refuses
 * anything reported while the WebView is not actually on claude.ai. Both fences are about
 * display - nothing in this app authenticates against the address.
 *
 * ## Why every method hops to the main thread
 *
 * Calls arrive on a private WebView JavaBridge thread, never the main thread. Touching Compose
 * state from there is an outright crash in some cases and a silent lost update in others, so
 * both entry points post rather than run inline.
 */
class MenuBridge(
    private val onOpenMenu: () -> Unit,
    private val onWebMenuMounted: (Boolean) -> Unit,
    private val onAccountEmail: (String) -> Unit,
) {

    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun openMenu() {
        main.post(onOpenMenu)
    }

    /**
     * Whether the page currently carries the menu button.
     *
     * False is as important as true: it is what puts the native fallback handle back when there
     * is no control row to mount into - the login page, the session list, or a claude.ai
     * restructure that breaks the DOM hook. Without this the app could end up with no reachable
     * entry point at all, which has already happened twice with earlier placements.
     */
    @JavascriptInterface
    fun setWebMenuMounted(mounted: Boolean) {
        main.post { onWebMenuMounted(mounted) }
    }

    /**
     * Who this WebView profile is signed in as, reported by `assets/ccm-account-email.js`.
     *
     * The app has no other way to learn this - the session lives inside the profile's cookie jar,
     * which is opaque to it - and without it the account switch can only name a profile slot
     * ("K4y Code · B") rather than an account.
     *
     * A value that is not an address is dropped silently rather than passed on: the page side
     * already applies the same rule, so anything arriving here in another shape came from
     * somewhere that is not the resolver, and the correct response to that is to do nothing.
     */
    @JavascriptInterface
    fun reportAccountEmail(email: String?) {
        val sanitized = AccountEmail.sanitize(email) ?: return
        main.post { onAccountEmail(sanitized) }
    }

    companion object {
        /**
         * The global the injected script calls. `assets/ccm-menu-button.js` hardcodes
         * `window.K4yCode`; `MenuBridgeNameTest` pins the two together so a rename here cannot
         * silently orphan the button.
         */
        const val NAME: String = "K4yCode"
    }
}
