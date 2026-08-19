package com.k4y.code.web

/**
 * What the app is allowed to remember as "where to open next time".
 *
 * ## The bug this exists to prevent
 *
 * The activity used to persist any `https://claude.ai/` URL it happened to be showing when it
 * was backgrounded. After the email-code login claude.ai lands on `/new`, not `/code` - so the
 * app stored `https://claude.ai/new`, opened there on every subsequent launch, and the userscript
 * correctly refused to run on it (its `@match`, and the document-start path guard that restores
 * that `@match`, are both `/code`-only). The result was a permanently near-empty page with no
 * way back that did not involve clearing app data.
 *
 * The rule is therefore not "persist claude.ai URLs" but "persist only a URL this app can
 * actually work on", and - just as important - a URL it cannot work on must leave the previous
 * good one ALONE. A trip through `/login`, an OAuth callback or `/new` is transient; the resume
 * point from the last real session is still the best answer available.
 */
object ResumePoint {

    /**
     * The value the store should hold after seeing [current], given it currently holds [stored].
     *
     * Returns [stored] unchanged for anything that is not a `/code` URL - never null-for-clear.
     * Clearing is a separate, deliberate action ("Clear data"), not something a stray navigation
     * gets to do.
     */
    fun next(stored: String?, current: String?): String? =
        if (UrlPolicy.isCodeUrl(current)) current else stored

    /**
     * The URL to open on launch, given what was stored.
     *
     * The filter is not redundant with [next]: a device that already ran an older build has a
     * bad value sitting in SharedPreferences right now, and this is what heals it on first launch
     * of a fixed build rather than waiting for a navigation to overwrite it.
     */
    fun startUrl(stored: String?): String =
        stored?.takeIf { UrlPolicy.isCodeUrl(it) } ?: UrlPolicy.CODE_URL
}
