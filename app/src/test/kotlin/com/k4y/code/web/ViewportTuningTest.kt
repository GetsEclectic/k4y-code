package com.k4y.code.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTuningTest {

    /**
     * These two were the prime suspects for the empty-page bug and were CLEARED by measurement: a
     * four-way emulator sweep found every vh unit at 0 in all four combinations. They stay off
     * because off is the cheaper side to be wrong on - claude.ai declares `width=device-width`, so
     * the layout width is identical either way - and they stay pinned here so that a future reader
     * who rediscovers the suspicion does not silently flip them back without re-running the sweep.
     */
    @Test
    fun `wide viewport and overview mode are off by default`() {
        assertFalse(ViewportTuning.DEFAULT.useWideViewPort)
        assertFalse(ViewportTuning.DEFAULT.loadWithOverviewMode)
    }

    /**
     * This one IS the fix, measured: an emulator A/B read `100vh` at 528 with `MATCH_PARENT`
     * (`lp=-1x-1`) and at 0 with the `WRAP_CONTENT` (`lp=-2x-2`) that Compose assigns a child with
     * no layout params of its own. WebView reads the requested height directly and turns
     * `WRAP_CONTENT` into a layout-size height of zero. Default it to false and the app ships the
     * empty page again.
     */
    @Test
    fun `match-parent layout params are on by default`() {
        assertTrue(ViewportTuning.DEFAULT.matchParentLayoutParams)
    }

    /**
     * Absent has to differ from explicitly-false, or an ordinary launch would silently run
     * whichever arm of the emulator experiment the extra's fallback value happened to name.
     */
    @Test
    fun `an absent override leaves the default alone`() {
        assertEquals(
            ViewportTuning.DEFAULT,
            ViewportTuning.of(wideViewPort = null, overviewMode = null, matchParent = null),
        )
    }

    @Test
    fun `each override is applied independently`() {
        assertEquals(
            ViewportTuning.DEFAULT.copy(useWideViewPort = true),
            ViewportTuning.of(wideViewPort = true, overviewMode = null),
        )
        assertEquals(
            ViewportTuning.DEFAULT.copy(loadWithOverviewMode = true),
            ViewportTuning.of(wideViewPort = null, overviewMode = true),
        )
        assertEquals(
            ViewportTuning.DEFAULT.copy(matchParentLayoutParams = false),
            ViewportTuning.of(wideViewPort = null, overviewMode = null, matchParent = false),
        )
        assertEquals(
            ViewportTuning(
                useWideViewPort = true,
                loadWithOverviewMode = true,
                matchParentLayoutParams = false,
            ),
            ViewportTuning.of(wideViewPort = true, overviewMode = true, matchParent = false),
        )
    }

    /**
     * `matchParent` defaults to null rather than to the shipped value, so that a caller that only
     * knows about the two older knobs cannot accidentally pin the newer one to a stale constant.
     */
    @Test
    fun `omitting the match-parent argument entirely still means absent`() {
        assertEquals(
            ViewportTuning.DEFAULT,
            ViewportTuning.of(wideViewPort = null, overviewMode = null),
        )
    }

    /**
     * The extra names are the emulator harness's interface to this build - `am start --ez
     * ccm_wide_viewport true`. Renaming one silently turns every sweep into repeated runs of the
     * same arm, so the strings are pinned here.
     */
    @Test
    fun `intent extra names are stable`() {
        assertEquals("ccm_wide_viewport", ViewportTuning.EXTRA_WIDE_VIEW_PORT)
        assertEquals("ccm_overview", ViewportTuning.EXTRA_OVERVIEW_MODE)
        assertEquals("ccm_match_parent", ViewportTuning.EXTRA_MATCH_PARENT)
    }
}
