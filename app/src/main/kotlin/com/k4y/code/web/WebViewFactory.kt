package com.k4y.code.web

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import com.k4y.code.account.Account

/**
 * Builds the one WebView the app shows, in the one order that works.
 *
 * ## The ordering is the feature
 *
 * `WebViewCompat.setProfile()` is a one-shot call on a virgin WebView. Its own documentation
 * lists five ways to make it throw `IllegalStateException`: the WebView was destroyed,
 * `getProfile()` was already called, a profile was already set, `evaluateJavascript()` already
 * ran, or the WebView already navigated. There is no way back from any of them - you cannot
 * re-point a live WebView at a different profile, which is exactly why switching accounts in
 * this app means building a NEW WebView (the activity calls `recreate()`), not re-binding this
 * one.
 *
 * So: construct, set the profile, and only then touch settings, cookies, clients and scripts.
 * Every step below is ordered deliberately and none of them is safe to move above `setProfile`.
 *
 * ## Why the scripts go on before the first load
 *
 * `addDocumentStartJavaScript` only affects navigations that start after it is registered.
 * Registering after `loadUrl` would leave the very first page - the one the app opens to -
 * running without the userscript.
 */
object WebViewFactory {

    private const val TAG = "K4yCode"

    /** claude.ai is the only origin the scripts are allowed to run on. */
    const val CLAUDE_ORIGIN: String = "https://claude.ai"

    /** The asset origin the self-test and the instrumentation fixtures use. */
    const val ASSET_ORIGIN: String = "https://${UrlPolicy.ASSET_HOST}"

    const val DEFAULT_URL: String = UrlPolicy.CODE_URL

    data class Callbacks(
        val onExternalUrl: (Uri) -> Unit,
        val onGoogleSignInBlocked: (Uri) -> Unit,
        val onLoadError: (String) -> Unit,
        val onPageStateChanged: (WebView) -> Unit,
        val onPageStarting: () -> Unit,
        val chromeClient: android.webkit.WebChromeClient,
    )

    data class Built(
        val webView: WebView,
        /**
         * True when `setProfile` could not be honoured and the WebView is on the default,
         * SHARED profile. The shell shows a banner in this state: quietly sharing one cookie
         * jar between two subscriptions is the worst possible failure this app can have.
         */
        val profileFallback: Boolean,
        val cookieManager: CookieManager,
    )

    @SuppressLint("SetJavaScriptEnabled")
    fun build(
        activity: Activity,
        account: Account,
        capabilities: WebViewCapabilities,
        scripts: List<String>,
        savedState: Bundle?,
        startUrl: String,
        callbacks: Callbacks,
        menuBridge: MenuBridge,
        tuning: ViewportTuning = ViewportTuning.DEFAULT,
    ): Built {
        // 0. chrome://inspect over adb. A process-global static, set before anything loads.
        // Deliberately on for the release variant too: this app is never published, it is a
        // personal tool, and being able to attach a real debugger to whatever Ben is actually
        // running is worth more than a hardening posture against an attacker who would already
        // need physical access and USB debugging enabled.
        WebView.setWebContentsDebuggingEnabled(true)

        // 1. A virgin WebView. Nothing may touch it before setProfile.
        //
        // MeasureLoggingWebView additionally logs the measure specs AND the layout params it is
        // handed. Those two together are what identified the zero-layout-height bug, and neither
        // is visible from inside the page - see [ViewportTuning].
        val webView = MeasureLoggingWebView(activity)

        // Layout params, before the view is ever handed to AndroidView. This app previously set
        // none at all, and Compose gives such a child WRAP_CONTENT, which WebView reads as "the
        // content decides my height" and turns into a layout-size height of zero - the empty-page
        // bug. MATCH_PARENT is both the measured fix and the correct request for a view filling a
        // fillMaxSize slot.
        if (tuning.matchParentLayoutParams) {
            webView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        // 2. The profile. First and only chance.
        var profileFallback = false
        if (capabilities.multiProfile) {
            try {
                WebViewCompat.setProfile(webView, account.profileName)
            } catch (e: IllegalStateException) {
                // Fall back to the default profile rather than crash, and make the degradation
                // visible. A crash here would be honest but useless; a silent fallback would be
                // usable but dishonest. The banner is the only acceptable answer.
                Log.e(TAG, "setProfile(${account.profileName}) failed - falling back to the default profile", e)
                profileFallback = true
            }
        } else {
            profileFallback = true
        }

        // 3. Settings.
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        @Suppress("DEPRECATION")
        settings.databaseEnabled = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(true)
        // Off by default, and the reasoning is worth the paragraph because the obvious setting is
        // the wrong one. Turning wide-viewport mode on looks right - it is what makes WebView
        // honour the page's own viewport meta - but it is also what hands WebView control of its
        // layout size, and the layout size height is the quantity measured at zero on device
        // while the view itself was a healthy 879 tall. claude.ai declares width=device-width, so
        // the width is identical either way, which makes off the cheaper side to be wrong on.
        // See [ViewportTuning] for the measurements and for the intent extras that sweep this.
        settings.useWideViewPort = tuning.useWideViewPort
        settings.loadWithOverviewMode = tuning.loadWithOverviewMode
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.userAgentString = browserLikeUserAgent(webView)

        // 4. Cookies, on THIS profile's CookieManager - not the global singleton, which is the
        // default profile's. Getting this wrong is the two-accounts-share-a-session bug.
        val cookieManager = resolveCookieManager(webView, profileFallback)
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // 5. Clients and the download listener.
        val assetLoader = WebViewAssetLoader.Builder()
            // Mounted at /code/ so a fixture served through it satisfies the userscript's own
            // path guard. Any other prefix and the wrapped userscript would return early and
            // the self-test would prove nothing.
            .addPathHandler("/code/", WebViewAssetLoader.AssetsPathHandler(activity))
            .build()
        webView.webViewClient = CcmWebViewClient(
            assetLoader = assetLoader,
            onExternalUrl = callbacks.onExternalUrl,
            onGoogleSignInBlocked = callbacks.onGoogleSignInBlocked,
            onLoadError = callbacks.onLoadError,
            onPageStateChanged = callbacks.onPageStateChanged,
            onPageStarting = callbacks.onPageStarting,
            fallbackScripts = if (capabilities.documentStartScript) null else scripts,
        )
        webView.webChromeClient = callbacks.chromeClient

        // The page-to-app channel, registered before the first navigation so the injected menu
        // button can never run against a WebView that has no bridge yet. See [MenuBridge] for why
        // exposing an interface here is acceptable - the surface is one dropdown and one boolean.
        webView.addJavascriptInterface(menuBridge, MenuBridge.NAME)
        val downloads = DownloadHandler(activity, cookieManager)
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            downloads.enqueue(url, userAgent, contentDisposition, mimeType, contentLength)
        }

        // 6. The document-start scripts, in order: prelude, wrapped userscript, marker, menu button.
        if (capabilities.documentStartScript) {
            val origins = setOf(CLAUDE_ORIGIN, ASSET_ORIGIN)
            scripts.forEachIndexed { index, script ->
                try {
                    WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
                } catch (e: RuntimeException) {
                    // A registration that fails takes the userscript with it. Log loudly with
                    // the script's size, because payload size crossing the Binder transaction
                    // limit is the plausible cause and the number is the diagnosis.
                    Log.e(TAG, "addDocumentStartJavaScript #$index failed (${script.length} chars)", e)
                }
            }
        }

        // 7. Restore or load. restoreState replays the back/forward list, so it must not be
        // followed by a loadUrl - that would push a duplicate entry on top of the restored one.
        val restored = savedState?.let { webView.restoreState(it) != null } ?: false
        if (!restored) {
            webView.loadUrl(startUrl)
        }

        return Built(webView = webView, profileFallback = profileFallback, cookieManager = cookieManager)
    }

    /**
     * The account's `CookieManager`, or the global one when we are on the default profile.
     *
     * `getProfile()` is safe here and only here: it is called AFTER `setProfile`, which is the
     * ordering its documentation requires.
     */
    fun resolveCookieManager(webView: WebView, profileFallback: Boolean): CookieManager =
        if (profileFallback) {
            CookieManager.getInstance()
        } else {
            runCatching { WebViewCompat.getProfile(webView).cookieManager }
                .getOrElse { CookieManager.getInstance() }
        }

    /**
     * The system WebView UA with its two "I am not a browser" tells removed.
     *
     * claude.ai sits behind Cloudflare, and a `cf-mitigated: challenge` response to a client
     * that does not look like a browser is a live possibility - one that would present as "the
     * app just shows a blank page" with nothing in the log to explain it. `; wv` and
     * `Version/4.0` are the two substrings that mark a UA as an Android WebView rather than
     * Chrome; everything else (Chrome version, device, platform) is left exactly as the system
     * reports it, because inventing a UA is how you end up pinned to a stale Chrome version
     * forever.
     */
    fun browserLikeUserAgent(webView: WebView): String = sanitizeUserAgent(webView.settings.userAgentString)

    /** Pure half of [browserLikeUserAgent], so the substitution can be reasoned about directly. */
    fun sanitizeUserAgent(userAgent: String): String =
        userAgent
            .replace("; wv)", ")")
            .replace("; wv", "")
            .replace(" Version/4.0", "")
            .replace("  ", " ")
            .trim()
}
