package com.k4y.code.account

/**
 * One claude.ai account K4y Code keeps side by side with the others.
 *
 * ## [profileName] is a PERMANENT on-disk identifier - never change how it is derived
 *
 * [profileName] is handed to `WebViewCompat.setProfile()`, and the WebView layer uses it as
 * the directory name for that account's cookie jar, localStorage, IndexedDB and service
 * workers. Changing `acct_a` to anything else does not migrate the data - it creates a brand
 * new empty profile, which reads to the user as "the app logged me out and lost my session
 * history". There is no recovery short of changing it back.
 *
 * [id] carries the same promise for SharedPreferences keys and intent extras.
 *
 * This used to be a two-constant enum (`A`, `B`) with the strings spelled out per constant.
 * It is a value class over [id] now that the roster is dynamic (2026-08-19: "I'd like k4y code
 * to support n accounts, not just two"), and the derivation is written so the two accounts that
 * already exist on Ben's phone come out byte-identical: `a` -> `acct_a`, `b` -> `acct_b`.
 * `AccountTest` pins exactly that with a golden assertion.
 *
 * ## Why [id] is a single lowercase letter
 *
 * It is concatenated into a WebView profile name and into preference keys, so it is not a place
 * for free-form text: an id containing `/`, `..` or a separator this class does not control
 * would reach a filesystem path. A single `a`-`z` character is trivially safe, keeps the derived
 * names identical to the ones already on disk, and caps the roster at 26 - which is far past
 * [AccountRoster.MAX_ACCOUNTS], the limit that actually applies.
 *
 * Ids are allocated by [AccountRoster.nextId] and validated by [fromId]; nothing else may mint
 * one, and in particular an id arriving from an intent extra is only ever resolved through
 * [fromId].
 */
@JvmInline
value class Account(val id: String) {

    /** WebView profile name. PERMANENT on-disk identifier - changing it logs the account out. */
    val profileName: String get() = PROFILE_PREFIX + id

    /**
     * The name shown when nothing better is known: the slot, not the account.
     *
     * `K4y Code · B` names a WebView profile directory, which Ben has to translate on every read
     * (2026-08-19). The address the profile is signed in as is the real name and is what the UI
     * shows whenever the page has reported one - see `AccountStore.email`. This is the fallback
     * for a slot that has never been signed in.
     */
    val label: String get() = "K4y Code · ${id.uppercase()}"

    /** Fully opaque ARGB accent. Opaque matters: TaskDescription rejects a translucent color. */
    val accentColor: Int get() = AccountPalette.colorFor(this)

    override fun toString(): String = "Account($id)"

    companion object {
        /** The prefix every profile directory name carries. Permanent - see the class KDoc. */
        const val PROFILE_PREFIX: String = "acct_"

        /** The first account, present in every roster and the one a cold launch lands on. */
        val A: Account = Account("a")

        /** The second account. Not special any more, but it exists on Ben's phone already. */
        val B: Account = Account("b")

        val DEFAULT: Account = A

        private val ID_SHAPE = Regex("^[a-z]$")

        /**
         * Resolves an [id] back to an [Account], or null when the string is not a well-formed one.
         *
         * Shape only - it deliberately does NOT check that the account is in the roster, because
         * the two questions have different answers in different places: an intent extra naming an
         * account that was removed is a stale launcher shortcut (fall back to the default), while
         * an extra naming `../../etc` is not an account id at all and must never reach a profile
         * name. `AccountRoster.resolve` is the one that answers the membership question.
         */
        fun fromId(id: String?): Account? =
            id?.takeIf { ID_SHAPE.matches(it) }?.let { Account(it) }
    }
}
