package com.k4y.code.account

/**
 * The claude.ai address an account is signed in as, as far as the app is allowed to believe it.
 *
 * The app cannot see inside a WebView profile, so this value only ever arrives from the page,
 * through `MenuBridge.reportAccountEmail` - which means it arrives from a source the app does not
 * control. [sanitize] is the single choke point every path runs through: the bridge before it
 * stores anything, and [AccountStore] again on the way back out, so a value written by an older
 * build or by anything else that ever touched those preferences still cannot reach the UI
 * unchecked.
 *
 * What it is defending against is display, not authentication: nothing in this app trusts the
 * address for anything except the words in a menu item. The bar is therefore "cannot make the
 * menu unreadable or misleading" - bounded length, no control characters, no newlines, and
 * recognisably an address rather than a sentence.
 */
object AccountEmail {

    /** RFC 5321's cap on a whole address. Anything longer is not an address. */
    const val MAX_LENGTH: Int = 254

    /**
     * Deliberately stricter than the RFC, and deliberately not a validator anyone should reuse
     * for sign-up: it exists to reject prose, markup and JSON fragments that merely contain an
     * `@`. Quoted local parts and IP-literal domains are rejected because no claude.ai account
     * has one, and accepting them would widen the shape for nothing.
     *
     * Kept in lockstep with `EMAIL_SHAPE` in `assets/ccm-account-email.js`, which applies the
     * same rule on the page side; `AccountEmailTest` pins the two together by reading the asset.
     */
    private val SHAPE = Regex(
        """^[^\s@"'<>]{1,64}@[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The address, or null when [raw] is absent, blank or not one.
     *
     * Trims surrounding whitespace, because a trailing newline out of a JSON blob is a formatting
     * artefact rather than a different address. Nothing else is normalised - lowercasing an
     * address the account itself displays with capitals would show Ben something he never typed.
     */
    fun sanitize(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return null
        if (trimmed.any { it.isISOControl() }) return null
        return trimmed.takeIf { SHAPE.matches(it) }
    }
}
