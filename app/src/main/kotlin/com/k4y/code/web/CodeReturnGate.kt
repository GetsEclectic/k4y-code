package com.k4y.code.web

/**
 * Steers the WebView back to `/code` after a page load lands somewhere else.
 *
 * ## Why this is needed at all
 *
 * The app opens `https://claude.ai/code`. When nobody is signed in, claude.ai bounces that to
 * its login flow, and when the email-code flow completes it lands the browser on `/new` - its
 * own default - not back on the `/code` deep link. The userscript does not run on `/new`, so
 * the user is left staring at stock claude.ai inside a chrome-less shell.
 *
 * ## Why an allowlist, and why it is the whole safety argument
 *
 * The obvious implementation - "redirect unless the path looks like an auth route" - is a
 * blocklist, and a blocklist that is wrong once means the app hijacks a step of the login flow
 * and Ben cannot sign in AT ALL. So the rule is inverted: redirect only FROM a small set of
 * known-safe signed-in landing pages ([LANDING_PATHS]). Any path this gate has never heard of -
 * including every present and future auth route, callback and interstitial - falls through
 * untouched, because "do nothing" is always a recoverable outcome and "navigate away mid-login"
 * is not.
 *
 * ## Why there is no "already reached /code, stand down" disarm
 *
 * There was one, and it is why the first version of this gate never fired on Ben's phone
 * (measured 2026-08-17: the WebView sat on `https://claude.ai/new` with the gate disarmed).
 * claude.ai serves a real document at `/code` to a signed-OUT visitor and resolves auth on the
 * client, so the app's own opening navigation counts as "reached /code" before the user has
 * even been shown the login form. Any flag set by that load is set too early to mean anything,
 * so the disarm reliably suppressed the one redirect it existed to allow.
 *
 * What replaces it is a property of the callback, not a flag: this gate only ever sees main-frame
 * PAGE LOADS. claude.ai is a single-page app, so moving from `/code` to `/new` inside it is a
 * `history.pushState` - it arrives at [noteVisited], never at [onPageFinished], and is left
 * alone. A deliberate in-app navigation is therefore immune by mechanism.
 *
 * A full page load onto a landing path, by contrast, is steered every time. In an app whose
 * entire purpose is `/code` that is the intended behavior, not a compromise.
 *
 * ## Bounded blast radius
 *
 * [MAX_CONSECUTIVE_STEERS] caps how many times in a row this will fire, so a `/code` that
 * bounced straight back to a landing path costs a couple of navigations rather than looping
 * forever. Reaching any non-landing page - `/code` itself, or a login route - clears the count,
 * because it proves the previous steer went somewhere and this is a new episode.
 *
 * Instances are per-WebView and single-threaded (WebView callbacks are all on the main thread).
 */
class CodeReturnGate {

    private var reachedCode = false
    private var consecutiveSteers = 0

    /**
     * True once this WebView has been on a `/code` page. Logging and tests only - deliberately
     * NOT part of the redirect decision, see the class doc.
     */
    val hasReachedCode: Boolean get() = reachedCode

    /** How many times in a row this gate has asked for a steer. Test-visible. */
    val steerCount: Int get() = consecutiveSteers

    /**
     * Record a URL the WebView is on without considering a redirect.
     *
     * Called for `history.pushState` transitions, which is how claude.ai moves between routes
     * once its SPA is running. Those are not page loads and must never trigger a navigation.
     */
    fun noteVisited(url: String?) {
        if (UrlPolicy.isCodeUrl(url)) reachedCode = true
    }

    /**
     * A main-frame load finished on [url]. Returns true iff the app should now navigate to
     * [UrlPolicy.CODE_URL].
     */
    fun onPageFinished(url: String?): Boolean {
        noteVisited(url)
        if (!isLanding(url)) {
            // Anywhere that is not a landing page ends the episode: either the steer worked and
            // we are on /code, or we are mid-login and must be left alone.
            consecutiveSteers = 0
            return false
        }
        if (consecutiveSteers >= MAX_CONSECUTIVE_STEERS) return false
        consecutiveSteers++
        return true
    }

    private fun isLanding(url: String?): Boolean {
        val path = UrlPolicy.claudePath(url) ?: return false
        return normalize(path) in LANDING_PATHS
    }

    companion object {

        /**
         * The only paths worth steering away from: claude.ai's signed-in entry points.
         *
         * Every one of these is a page you can only be looking at after a completed login, and
         * none of them is a step in any login flow. Adding to this list is the one change that
         * can break signing in, so a new entry needs the same argument.
         */
        val LANDING_PATHS: Set<String> = setOf("", "/", "/new", "/chats", "/recents", "/projects")

        /**
         * Consecutive steers before the gate gives up for good.
         *
         * Two, not one: the observed failure needed a single steer, but a transient - a load that
         * lands on `/new` while the session is still settling - deserves one retry. Above that it
         * is a bounce loop and the honest move is to stop and let the user use "Go to Code".
         */
        const val MAX_CONSECUTIVE_STEERS: Int = 2

        /** Trailing slashes are not meaningful here; `/new/` is the same landing page as `/new`. */
        private fun normalize(path: String): String =
            if (path.length > 1 && path.endsWith("/")) path.dropLast(1) else path
    }
}
