package com.k4y.code.web

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast

/**
 * Hands a download off to the system `DownloadManager`.
 *
 * The cookie header is the whole reason this is not one line: claude.ai attachments are behind
 * the session, and `DownloadManager` runs in a different process with no access to the WebView's
 * cookie jar. Without replaying the cookies for the profile that initiated the download, the
 * download silently fetches a login page and saves it as the file.
 *
 * Which cookie jar matters here too - [cookieManager] is the ACCOUNT's `CookieManager` (from
 * `Profile.getCookieManager()`), not the global singleton, so an account-A download never
 * carries account-B's session.
 */
class DownloadHandler(
    private val context: Context,
    private val cookieManager: CookieManager,
) {

    fun enqueue(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
    ) {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https")) {
            // DownloadManager only speaks http(s). A blob:/data: URL would throw, so say so
            // rather than crash on a link the page happened to render.
            Log.w(TAG, "refusing to download unsupported scheme: $url")
            Toast.makeText(context, "That download type is not supported.", Toast.LENGTH_SHORT).show()
            return
        }

        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val request = DownloadManager.Request(uri).apply {
            setMimeType(mimeType)
            userAgent?.let { addRequestHeader("User-Agent", it) }
            cookieManager.getCookie(url)?.takeIf { it.isNotBlank() }?.let {
                addRequestHeader("Cookie", it)
            }
            addRequestHeader("Referer", url)
            setTitle(fileName)
            setDescription("K4y Code download")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        }

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (manager == null) {
            Log.w(TAG, "no DownloadManager service available")
            return
        }
        runCatching { manager.enqueue(request) }
            .onSuccess {
                Log.i(TAG, "download enqueued: $fileName ($contentLength bytes)")
                Toast.makeText(context, "Downloading $fileName", Toast.LENGTH_SHORT).show()
            }
            .onFailure { e ->
                Log.w(TAG, "download failed to enqueue: $url", e)
                Toast.makeText(context, "Download failed to start.", Toast.LENGTH_SHORT).show()
            }
    }

    private companion object {
        const val TAG = "K4yCode"
    }
}
