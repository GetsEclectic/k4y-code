package com.k4y.code.web

import android.net.Uri
import android.util.Log
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

/**
 * Navigation policy plus the two fallbacks that keep the app honest when something is missing.
 *
 * Everything that is not claude.ai / anthropic.com leaves for a Custom Tab, so an OAuth
 * callback, a docs link or a GitHub link never strands the user inside an app-shaped browser
 * with no address bar and no way back.
 */
class CcmWebViewClient(
    private val assetLoader: WebViewAssetLoader,
    private val onExternalUrl: (Uri) -> Unit,
    private val onGoogleSignInBlocked: (Uri) -> Unit,
    private val onLoadError: (String) -> Unit,
    private val onPageStateChanged: (WebView) -> Unit,
    /**
     * Fires as a new document starts loading, before any of its scripts run.
     *
     * The one thing this resets is "does the page currently carry the app's menu button". That
     * has to be pessimistic on every navigation: the injected script reports `true` only once it
     * has actually mounted the button, so assuming the outgoing page's answer still holds would
     * leave the app with no visible entry point on any page that has no control row.
     */
    private val onPageStarting: () -> Unit,
    /**
     * Non-null only in the degraded mode where `DOCUMENT_START_SCRIPT` is unsupported. Then the
     * scripts are injected at `onPageStarted`, which is strictly worse: the userscript's gesture
     * firewall, keyboard guard and swipe-nav all register capture-phase listeners and are
     * written assuming they run before the React app mounts. It is a fallback, not a mode we
     * are happy with, and the shell says so on screen while it is active.
     */
    private val fallbackScripts: List<String>?,
    /**
     * Per-WebView state for the one-shot "return to /code after the post-login landing" steer.
     * See [CodeReturnGate] for why this is an allowlist and why it can only fire once.
     */
    private val codeReturnGate: CodeReturnGate = CodeReturnGate(),
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        return when (UrlPolicy.decide(request.url)) {
            UrlPolicy.Decision.InApp -> false
            UrlPolicy.Decision.BlockedGoogleSignIn -> {
                onGoogleSignInBlocked(request.url)
                true
            }

            UrlPolicy.Decision.External -> {
                onExternalUrl(request.url)
                true
            }
        }
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        onPageStarting()
        val scripts = fallbackScripts ?: return
        scripts.forEach { script -> view.evaluateJavascript(script, null) }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        onPageStateChanged(view)
        if (codeReturnGate.onPageFinished(url)) {
            Log.i(TAG, "landed on $url after login - steering back to ${UrlPolicy.CODE_URL}")
            view.loadUrl(UrlPolicy.CODE_URL)
        }
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        // claude.ai/code is a single-page app: it changes sessions with history.pushState, not
        // page loads. This is the callback that fires for both, which makes it the only correct
        // place to recompute whether Back has anywhere to go.
        onPageStateChanged(view)
        // A pushState into /code is proof the user got where they were going; it must disarm the
        // steer, but it must never trigger one - a pushState is not a page load.
        codeReturnGate.noteVisited(url)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        super.onReceivedError(view, request, error)
        if (!request.isForMainFrame) return
        val description = runCatching { error.description?.toString() }.getOrNull().orEmpty()
        Log.w(TAG, "main-frame load error for ${request.url}: $description")
        onLoadError(description.ifBlank { "The page could not be loaded." })
    }

    private companion object {
        const val TAG = "K4yCode"
    }
}
