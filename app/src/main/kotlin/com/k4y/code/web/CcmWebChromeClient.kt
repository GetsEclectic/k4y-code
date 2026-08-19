package com.k4y.code.web

import android.net.Uri
import android.os.Message
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * The browser-shaped behaviours a bare WebView does not implement: file pickers, device
 * permissions, `target=_blank`, and the page's console.
 */
class CcmWebChromeClient(
    /**
     * Shows a document picker and delivers the result. The implementation MUST call [deliver]
     * exactly once, with null on cancel.
     *
     * A null result on cancel is not a nicety: the page's `<input type="file">` element is
     * blocked until the WebView's callback is invoked, and if it never is, that input stays
     * wedged for the life of the document. There is no timeout and no second chance - the user
     * has to reload the page. Ben attaches images to prompts constantly, so this is the
     * difference between a working app and one that breaks the first time he taps Cancel.
     */
    private val openDocuments: (mimeTypes: Array<String>, deliver: (Array<Uri>?) -> Unit) -> Unit,
    /** Requests the Android runtime permissions behind a set of WebView resource ids. */
    private val requestPermissions: (androidPermissions: Array<String>, granted: (Boolean) -> Unit) -> Unit,
    /** Routes a `target=_blank` URL through the same policy as any other navigation. */
    private val onPopupUrl: (Uri) -> Unit,
) : WebChromeClient() {

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        // `ValueCallback` is an unannotated Java interface and its contract explicitly wants
        // null for "cancelled". Widening the type argument once here, at the boundary, is safe
        // under erasure and keeps every call site below in plain nullable Kotlin instead of
        // scattering casts (or worse, substituting an empty array and hoping WebView reads it
        // as a cancel).
        @Suppress("UNCHECKED_CAST")
        val nullable = filePathCallback as ValueCallback<Array<Uri>?>
        var delivered = false
        openDocuments(resolveMimeTypes(fileChooserParams)) { uris ->
            if (delivered) return@openDocuments
            delivered = true
            nullable.onReceiveValue(uris?.takeIf { it.isNotEmpty() })
        }
        return true
    }

    override fun onPermissionRequest(request: PermissionRequest) {
        val androidPermissions = request.resources.mapNotNull { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> android.Manifest.permission.RECORD_AUDIO
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> android.Manifest.permission.CAMERA
                else -> null
            }
        }.distinct()

        if (androidPermissions.isEmpty()) {
            // Protected media ids and anything else we do not understand: deny rather than
            // grant a capability we cannot describe to the user.
            request.deny()
            return
        }

        requestPermissions(androidPermissions.toTypedArray()) { granted ->
            if (granted) request.grant(request.resources) else request.deny()
        }
    }

    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message,
    ): Boolean {
        // `setSupportMultipleWindows(true)` is on so this callback fires at all. Without it a
        // target=_blank anchor is silently dropped - the tap does nothing and the user has no
        // idea why. A throwaway WebView catches the URL the page wanted to open, hands it to the
        // normal policy, and is destroyed before it ever loads anything.
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        val relay = WebView(view.context)
        relay.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(
                relayView: WebView,
                request: android.webkit.WebResourceRequest,
            ): Boolean {
                onPopupUrl(request.url)
                // Destroy on the next loop turn: destroying a WebView from inside one of its own
                // callbacks is a use-after-free waiting to happen.
                relayView.post { relayView.destroy() }
                return true
            }
        }
        transport.webView = relay
        resultMsg.sendToTarget()
        return true
    }

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        Log.i(
            TAG,
            "console ${consoleMessage.messageLevel()} ${consoleMessage.message()} " +
                "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})",
        )
        return true
    }

    private fun resolveMimeTypes(params: FileChooserParams): Array<String> {
        val accept = params.acceptTypes
            .filterNotNull()
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotBlank() }

        // OpenMultipleDocuments takes MIME types only. An accept="" or an extension-based
        // accept (".png") has no MIME type to give it, so fall back to everything rather than
        // hand ACTION_OPEN_DOCUMENT a filter it will match nothing against.
        val mimeTypes = accept.filter { it.contains('/') }
        val resolved = when {
            mimeTypes.isNotEmpty() -> mimeTypes
            // isCaptureEnabled means the page asked for a camera/mic capture. There is no
            // capture intent behind a document picker, so narrow to the media type the page
            // wanted and let the user pick an existing file, which is what a capture-less
            // picker can honestly offer.
            params.isCaptureEnabled -> listOf("image/*")
            else -> listOf("*/*")
        }
        return resolved.distinct().toTypedArray()
    }

    private companion object {
        const val TAG = "K4yCode"
    }
}
