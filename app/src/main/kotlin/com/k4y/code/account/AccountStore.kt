package com.k4y.code.account

import android.content.Context
import android.content.SharedPreferences

/**
 * Everything K4y Code persists outside the WebView profiles themselves.
 *
 * Deliberately small: which accounts exist, which one was used last, which address each is
 * signed in as, and where each was when it was last backgrounded. The actual sessions, cookies
 * and localStorage live inside the WebView profile directories, which this class never touches.
 *
 * Every decision about the roster - what an absent value means, which id a new account gets,
 * whether a removal is allowed - lives in [AccountRoster] rather than here, because this class
 * needs a `Context` and the module has no Robolectric. What is left here is storage.
 *
 * The per-account userscript module flags that used to live here went with the menu checkboxes
 * that set them; [MODULE_FLAGS_ON] is the constant that replaced the stored map.
 */
class AccountStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * The accounts that exist, in the order they were added.
     *
     * An install that predates the multi-account change has no stored value and gets
     * [AccountRoster.DEFAULT] - the two accounts it already had. See [AccountRoster] for why
     * that default is the migration.
     */
    var accounts: List<Account>
        get() = AccountRoster.parse(prefs.getString(KEY_ACCOUNTS, null))
        set(value) = prefs.edit().putString(KEY_ACCOUNTS, AccountRoster.serialize(value)).apply()

    /**
     * The account the next plain launcher tap should open.
     *
     * Resolved against the roster on the way out: the stored account can have been removed since
     * it was written, and binding a WebView to a profile that is no longer on the roster would
     * show a session the UI offers no way to reach or clear.
     */
    var lastAccount: Account
        get() = AccountRoster.resolve(accounts, Account.fromId(prefs.getString(KEY_LAST_ACCOUNT, null)))
        set(value) = prefs.edit().putString(KEY_LAST_ACCOUNT, value.id).apply()

    /**
     * Adds an account and returns it, or null when the roster is full.
     *
     * Nothing is created on disk here. A WebView profile comes into existence the first time
     * something binds to it, so the new account is an empty slot until it is opened - which is
     * also why adding one is free and instant.
     */
    fun addAccount(): Account? {
        val next = AccountRoster.add(accounts) ?: return null
        accounts = next
        return next.last()
    }

    /**
     * Drops [account] from the roster and forgets everything stored about it.
     *
     * False when [AccountRoster.remove] refuses - an unknown account, or the last one standing.
     *
     * This does NOT delete the WebView profile: that needs a live `ProfileStore` and belongs to
     * the caller that has one. The order matters and the caller owns it - delete the profile
     * first, then call this - because a roster entry with an orphaned profile behind it is
     * recoverable (re-add the id) while a deleted profile with a live roster entry is a slot
     * claiming to hold a session that is gone.
     */
    fun removeAccount(account: Account): Boolean {
        val next = AccountRoster.remove(accounts, account) ?: return false
        accounts = next
        clearAccountPrefs(account)
        setLastUrl(account, null)
        if (Account.fromId(prefs.getString(KEY_LAST_ACCOUNT, null)) == account) {
            lastAccount = AccountRoster.first(next)
        }
        return true
    }

    fun lastUrl(account: Account): String? =
        prefs.getString(keyLastUrl(account), null)?.takeIf { it.isNotBlank() }

    /**
     * The claude.ai address this account is signed in as, as last reported by the page, or null
     * when no page has reported one yet.
     *
     * Re-sanitised on the way out rather than trusted because it was sanitised on the way in: the
     * preference file outlives every build that ever wrote to it, and this is the value that ends
     * up as menu text.
     */
    fun email(account: Account): String? =
        AccountEmail.sanitize(prefs.getString(keyEmail(account), null))

    /**
     * Records the address, or forgets it when [email] is null or not an address.
     *
     * Persisted because it has to survive the account it describes NOT being loaded: the switch
     * items name the OTHER accounts, whose WebView profiles are not running and cannot be asked.
     * That is the whole reason this is stored rather than held in memory.
     */
    fun setEmail(account: Account, email: String?) {
        val sanitized = AccountEmail.sanitize(email)
        val editor = prefs.edit()
        if (sanitized == null) editor.remove(keyEmail(account)) else editor.putString(keyEmail(account), sanitized)
        editor.apply()
    }

    fun setLastUrl(account: Account, url: String?) {
        val editor = prefs.edit()
        if (url.isNullOrBlank()) editor.remove(keyLastUrl(account)) else editor.putString(keyLastUrl(account), url)
        editor.apply()
    }

    /** Drops the app-side state for one account. Does not touch the WebView profile. */
    fun clearAccountPrefs(account: Account) {
        val editor = prefs.edit()
        editor.remove(keyLastUrl(account))
        // The address goes with the session it named. Leaving it behind would label a signed-out
        // profile with whoever used to be in it, and the next sign-in could be a different account.
        editor.remove(keyEmail(account))
        // Nothing writes these any more, but an install that predates 2026-08-18 still carries
        // whatever the menu's checkboxes last set. Clearing them here keeps a clear-data from
        // leaving stale keys behind forever.
        MODULE_FLAG_KEYS.forEach { editor.remove(legacyKeyFlag(account, it)) }
        editor.apply()
    }

    private fun keyLastUrl(account: Account) = "last_url_${account.id}"

    private fun keyEmail(account: Account) = "email_${account.id}"

    private fun legacyKeyFlag(account: Account, flag: String) = "flag_${account.id}_$flag"

    companion object {
        private const val PREFS_NAME = "k4y_code"
        private const val KEY_LAST_ACCOUNT = "last_account"
        private const val KEY_ACCOUNTS = "accounts"

        /**
         * The userscript's own localStorage flag keys. Mirrors the `window.__ccmFlags` block in
         * claude-code-mobile.user.js; [MODULE_FLAGS_ON] is what actually gets seeded into the
         * page, and `AccountTest` pins every key here against the bundled script so a renamed
         * flag cannot be silently seeded under a dead name.
         */
        val MODULE_FLAG_KEYS: List<String> = listOf(
            "ccmNoKbOnSwitch",
            "ccmSteer",
            "ccmIW",
            "ccmZoom",
            "ccmBranch",
            "ccmSugg",
        )

        /**
         * What the app seeds into every page: all six modules on.
         *
         * They used to be per-account and switchable from the menu, one checkbox each. Ben had
         * never turned one off and the six rows cost more menu than they were worth (2026-08-18:
         * "they take up a lot of space and I don't use them"), so the switches are gone and this
         * is the constant that replaced them - the same value the userscript itself falls back to
         * when a key is absent from localStorage, so the page behaves as it always did. A module
         * that misbehaves in the WebView now needs a build rather than two taps, which is a fair
         * trade for a personal app distributed over FAD.
         */
        val MODULE_FLAGS_ON: Map<String, Boolean> = MODULE_FLAG_KEYS.associateWith { true }
    }
}
