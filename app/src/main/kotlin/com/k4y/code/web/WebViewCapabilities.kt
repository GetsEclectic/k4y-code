package com.k4y.code.web

import android.content.Context
import android.util.Log
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * What the WebView on THIS device can actually do.
 *
 * The system WebView updates through Play independently of this APK, so the answers change
 * under a build that never changed. Every one of these probes is therefore asked at runtime,
 * every launch, and the resulting degraded modes are visible to the user rather than silent.
 *
 * The `getCurrentWebViewPackage()` log line is a permanent canary: when the app starts
 * behaving differently with no APK change, the WebView provider's name and version is the
 * first thing worth reading out of `adb logcat`.
 */
data class WebViewCapabilities(
    val multiProfile: Boolean,
    val documentStartScript: Boolean,
    val saveState: Boolean,
    val providerName: String,
    val providerVersion: String,
) {

    /**
     * Every account needs its own cookie jar. Without `MULTI_PROFILE` they would all share one,
     * which is not a smaller version of the feature - it is several subscriptions silently
     * fighting over one session. The roster collapses to its first account instead, and adding
     * or switching is disabled rather than run in that state.
     */
    val multipleAccountsAvailable: Boolean get() = multiProfile

    companion object {
        private const val TAG = "K4yCode"

        @Volatile
        private var logged = false

        fun probe(context: Context): WebViewCapabilities {
            val pkg = runCatching { WebViewCompat.getCurrentWebViewPackage(context) }.getOrNull()
            val caps = WebViewCapabilities(
                multiProfile = supported(WebViewFeature.MULTI_PROFILE),
                documentStartScript = supported(WebViewFeature.DOCUMENT_START_SCRIPT),
                saveState = supported(WebViewFeature.SAVE_STATE),
                providerName = pkg?.packageName ?: "unknown",
                providerVersion = pkg?.versionName ?: "unknown",
            )
            if (!logged) {
                logged = true
                Log.i(
                    TAG,
                    "webview provider=${caps.providerName} version=${caps.providerVersion} " +
                        "multiProfile=${caps.multiProfile} " +
                        "documentStartScript=${caps.documentStartScript} " +
                        "saveState=${caps.saveState}",
                )
            }
            return caps
        }

        /**
         * `isFeatureSupported` reads a static feature list, but an old or unusual WebView
         * provider can make it throw rather than return false - which would take the app down
         * at startup over a capability question. Treat a throw as "not supported".
         */
        private fun supported(feature: String): Boolean =
            runCatching { WebViewFeature.isFeatureSupported(feature) }.getOrDefault(false)
    }
}
