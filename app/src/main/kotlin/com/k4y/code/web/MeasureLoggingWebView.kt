package com.k4y.code.web

import android.content.Context
import android.util.Log
import android.view.View
import android.webkit.WebView

/**
 * A [WebView] that reports the measure specs it is handed, for the first few layout passes.
 *
 * ## Why the measure MODE is worth a whole class
 *
 * Chromium keeps two heights for a page. The frame rect is what `innerHeight`,
 * `documentElement.clientHeight` and a `position: fixed` percentage read. The *layout size* is
 * what the initial containing block resolves against, and therefore what every `vh`-family unit
 * and every ICB-relative percentage height resolves against. On device and on the emulator this
 * app measured a healthy frame rect and a layout-size height of 0, which collapses claude.ai's
 * `h-screen` shell to nothing while every diagnostic inside the page still reports a healthy
 * viewport.
 *
 * Android's `AwLayoutSizer` expresses "let the content decide the height" as a layout-size height
 * of exactly 0. The plausible guess is that it reads the height measure MODE, and this class was
 * built to test that guess. It refuted it: an emulator A/B on 2026-08-17 logged
 * `h=EXACTLY=528` in BOTH the healthy and the broken arm. The mode was never the input.
 *
 * What the same two lines DID separate is the layout params - `lp=-1x-1` (`MATCH_PARENT`) measured
 * `vh` at a correct 528, `lp=-2x-2` (`WRAP_CONTENT`) measured it at 0. WebView reads the requested
 * height directly, and a `WRAP_CONTENT` request zeroes the layout size no matter how the view is
 * then measured.
 *
 * That distinction is invisible from inside the page - which is why the investigation could
 * measure the symptom to the pixel and still not name the cause - so the logging stays: it is the
 * only place the two candidate inputs are visible side by side, and it is what will catch a
 * regression that puts `WRAP_CONTENT` back.
 *
 * Logging is capped at [MAX_LOGGED_PASSES] because layout runs constantly and the interesting
 * passes are the first ones; an uncapped log would bury them and cost battery for nothing.
 */
class MeasureLoggingWebView(context: Context) : WebView(context) {

    private var loggedPasses = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (loggedPasses < MAX_LOGGED_PASSES) {
            loggedPasses++
            Log.i(
                TAG,
                "CCM_MEASURE pass=$loggedPasses " +
                    "w=${specToString(widthMeasureSpec)} h=${specToString(heightMeasureSpec)} " +
                    "lp=${layoutParams?.let { "${it.width}x${it.height}" } ?: "null"}",
            )
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    companion object {
        private const val TAG = "K4yCode"

        /** Enough passes to see the initial layout settle, few enough to stay greppable. */
        const val MAX_LOGGED_PASSES: Int = 6

        /**
         * `mode=size`, with the mode spelled out.
         *
         * [View.MeasureSpec.toString] exists but prints a human sentence that is awkward to grep
         * and does not survive being embedded in a longer log line cleanly.
         */
        fun specToString(spec: Int): String {
            val mode = when (View.MeasureSpec.getMode(spec)) {
                View.MeasureSpec.EXACTLY -> "EXACTLY"
                View.MeasureSpec.AT_MOST -> "AT_MOST"
                View.MeasureSpec.UNSPECIFIED -> "UNSPECIFIED"
                else -> "UNKNOWN"
            }
            return "$mode=${View.MeasureSpec.getSize(spec)}"
        }
    }
}
