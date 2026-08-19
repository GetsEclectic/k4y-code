package com.k4y.code.web

/**
 * The two `WebSettings` knobs that decide whether viewport-height units mean anything.
 *
 * ## Why this is a type and not two literals in [WebViewFactory]
 *
 * Measured on a real device against `https://claude.ai/code`, in one layout pass:
 *
 * ```
 * innerHeight 879   documentElement.clientHeight 879   visualViewport.height 879.11
 * position:fixed;    height:100%  -> 879.11      (correct - fixed resolves against the viewport)
 * position:absolute; height:100%  ->   0         (the initial containing block height is 0)
 * 100vh / 100dvh / 100svh / 100lvh ->   0
 * 100vw                            -> 448        (correct)
 * ```
 *
 * Blink keeps two heights. The frame rect is what `clientHeight`, `innerHeight` and a
 * `position: fixed` percentage read, and it was right. The *layout size* is what the initial
 * containing block - and therefore every viewport-height unit and every percentage height -
 * resolves against, and its height was 0. Normally the layout size is pinned to the frame rect;
 * Android WebView is one of the few embedders that deliberately unpins them.
 *
 * ## These two settings are NOT the cause - that is measured, not assumed
 *
 * The obvious suspects were [useWideViewPort] and [loadWithOverviewMode], because wide-viewport
 * mode is what makes WebView drive its own layout size. A four-way emulator sweep over both knobs
 * (`ccm_viewport_probe.py --sweep`, 2026-08-17) measured `vh/dvh/svh/lvh` and an ICB-relative
 * percentage at 0 in ALL FOUR arms, against the app's own bundled fixture with `innerHeight` a
 * healthy 528. So the knobs are innocent, and they are kept here only because they remain
 * addressable for bisection - not because flipping them fixes anything.
 *
 * That sweep did establish something better than a fix: the bug reproduces on a leased emulator,
 * on a local fixture, with no network and no claude.ai involved. It is an embedder-level defect
 * in this app, not a property of the site or of Ben's phone.
 *
 * Two further measurements narrowed it to the layout size specifically rather than anything the
 * page does. A reload taken with the view already 879 tall did not change the reading, so it is
 * standing configuration and not a stale first layout. And a CDP
 * `Emulation.setDeviceMetricsOverride` of 400x500 moved `clientHeight` to 500 and `100vw` to 400
 * while `100vh` stayed at 0, so the height axis is pinned independently of everything Blink will
 * let an override touch.
 *
 * claude.ai's shell is `h-screen` on `html` and `min-h-screen` on `body`, so a zero layout height
 * collapses the entire app to nothing while every diagnostic inside the page still reports a
 * healthy 879-pixel viewport. That is the almost-empty-page bug, and it is invisible from the
 * page side.
 *
 * ## The cause: the requested LayoutParams height, not the measure mode
 *
 * `AwLayoutSizer` expresses "let the content decide my height" as a layout-size height of exactly
 * 0. The plausible guess was that it decides that from the height measure MODE, and
 * `MeasureLoggingWebView` was built to read that mode off logcat rather than argue it from source.
 * It refuted the guess: a three-arm emulator sweep on 2026-08-17 logged `h=EXACTLY=528` in BOTH
 * the healthy and the broken arm.
 *
 * What those same two lines DID separate is the requested layout params:
 *
 * ```
 * lp=-1x-1  (MATCH_PARENT)   h=EXACTLY=528   100vh -> 528   healthy
 * lp=-2x-2  (WRAP_CONTENT)   h=EXACTLY=528   100vh ->   0   broken
 * ```
 *
 * This app never set layout params on the WebView at all, and Compose's `AndroidView` gives a
 * child with none of its own `WRAP_CONTENT`. WebView reads the requested height directly, so that
 * request zeroed the layout size no matter how the view was then measured.
 * [matchParentLayoutParams] makes the request explicit, and it is the fix.
 *
 * Keeping every knob addressable by intent extra is what makes this A/B-able on an emulator from
 * a single build, measured against the bundled fixture, rather than one rebuild per guess.
 */
data class ViewportTuning(
    /**
     * `WebSettings.setUseWideViewPort`.
     *
     * Off by default. claude.ai declares `width=device-width`, so the layout width with this off
     * (the view's own width) is the same 448 it computes with it on - there is nothing to gain
     * on the width axis, and the height axis is where it does damage.
     */
    val useWideViewPort: Boolean,
    /**
     * `WebSettings.setLoadWithOverviewMode`.
     *
     * Off by default, and paired with [useWideViewPort] because overview mode only means
     * anything when WebView is deriving its own layout size in the first place.
     */
    val loadWithOverviewMode: Boolean,
    /**
     * Give the WebView explicit `MATCH_PARENT` layout params before it is handed to `AndroidView`.
     *
     * On by default, because this is the fix. The app previously set no layout params at all, and
     * Compose's `AndroidView` hands such a child `WRAP_CONTENT`; WebView reads that requested
     * height as "the content decides" and gives the page a layout-size height of 0. An emulator
     * A/B measured `100vh` at 528 with `MATCH_PARENT` and at 0 with `WRAP_CONTENT`, with an
     * identical `EXACTLY=528` measure spec in both arms. `MATCH_PARENT` is also just the correct
     * request for a view that fills a `fillMaxSize` slot; the extra stays so the broken arm
     * remains reproducible on demand.
     */
    val matchParentLayoutParams: Boolean,
) {
    companion object {
        /** Intent extra (`--ez`) overriding [useWideViewPort], for emulator bisection. */
        const val EXTRA_WIDE_VIEW_PORT: String = "ccm_wide_viewport"

        /** Intent extra (`--ez`) overriding [loadWithOverviewMode], for emulator bisection. */
        const val EXTRA_OVERVIEW_MODE: String = "ccm_overview"

        /** Intent extra (`--ez`) overriding [matchParentLayoutParams], for emulator bisection. */
        const val EXTRA_MATCH_PARENT: String = "ccm_match_parent"

        val DEFAULT: ViewportTuning = ViewportTuning(
            useWideViewPort = false,
            loadWithOverviewMode = false,
            matchParentLayoutParams = true,
        )

        /**
         * [DEFAULT], with any override that was actually supplied applied on top.
         *
         * Null means "the extra was absent", which is deliberately different from `false`: an
         * absent extra has to leave the shipped default alone, or every ordinary launch would
         * silently run whichever arm of the experiment `getBooleanExtra`'s fallback happened to
         * name.
         */
        fun of(
            wideViewPort: Boolean?,
            overviewMode: Boolean?,
            matchParent: Boolean? = null,
        ): ViewportTuning = ViewportTuning(
            useWideViewPort = wideViewPort ?: DEFAULT.useWideViewPort,
            loadWithOverviewMode = overviewMode ?: DEFAULT.loadWithOverviewMode,
            matchParentLayoutParams = matchParent ?: DEFAULT.matchParentLayoutParams,
        )
    }
}
