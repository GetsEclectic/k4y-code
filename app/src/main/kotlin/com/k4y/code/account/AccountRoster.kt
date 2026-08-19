package com.k4y.code.account

/**
 * Which accounts exist, as pure logic over a list.
 *
 * `AccountStore` owns the one line of SharedPreferences this reads and writes; everything that
 * decides anything lives here, because none of it needs a `Context` and all of it is exactly the
 * part worth testing. There is no Robolectric in this module, so logic that hides inside
 * `AccountStore` is logic that ships untested.
 *
 * ## The stored form, and why an absent value means two accounts
 *
 * The roster persists as a comma-separated list of [Account.id]s in roster order - `a,b` for
 * every install that predates the multi-account change, because that is what [DEFAULT] returns
 * when the preference is absent. That default IS the migration: the app shipped with exactly
 * accounts A and B, both very likely signed in, and their profile directories (`acct_a`,
 * `acct_b`) are already on disk. Any other default would silently orphan one of Ben's two
 * logins on first launch of the new build - the profile would still exist, but nothing in the
 * UI would reach it.
 *
 * The cost is that a genuinely fresh install also starts with two slots, one of them never
 * signed in. That is precisely today's behaviour, and it is removable in two taps.
 *
 * ## What parsing throws away
 *
 * Anything [Account.fromId] does not admit, and any duplicate. A malformed entry is dropped
 * rather than promoted to an error: this value is read on the launch path, and an app that
 * refuses to start because a preference has a stray character in it is worse than one that
 * starts with the accounts it could still recognise. A roster that parses to nothing at all
 * falls back to [DEFAULT] for the same reason.
 */
object AccountRoster {

    /** The separator in the stored form. Not a character [Account.fromId] can admit. */
    private const val SEPARATOR = ","

    /** How many accounts can coexist. One per accent - see [AccountPalette]. */
    const val MAX_ACCOUNTS: Int = 12

    /** What an install with no stored roster has: the two accounts the app shipped with. */
    val DEFAULT: List<Account> = listOf(Account.A, Account.B)

    /** Ids [nextId] may allocate, in the order it prefers them. */
    private val ALLOCATABLE: List<Account> = ('a'..'z').take(MAX_ACCOUNTS).map { Account(it.toString()) }

    /** The stored form of [accounts]. */
    fun serialize(accounts: List<Account>): String = accounts.joinToString(SEPARATOR) { it.id }

    /**
     * The roster [raw] describes, or [DEFAULT] when it describes none.
     *
     * Order is preserved, because it is the order the switch items appear in and Ben chose it by
     * adding the accounts in that order.
     */
    fun parse(raw: String?): List<Account> {
        val parsed = raw.orEmpty()
            .split(SEPARATOR)
            .mapNotNull { Account.fromId(it.trim()) }
            .distinct()
            .take(MAX_ACCOUNTS)
        return parsed.ifEmpty { DEFAULT }
    }

    /**
     * The id a new account would get: the lowest allocatable one not already in [roster].
     *
     * Lowest-unused rather than next-after-the-highest, so removing an account frees its slot
     * again. Reuse is safe because removing an account deletes its WebView profile - a reused
     * id therefore names a genuinely empty profile, not a stranger's leftover session. It also
     * keeps the ids Ben sees short and the accents at the top of the palette.
     *
     * Null when the roster is full.
     */
    fun nextId(roster: List<Account>): Account? =
        ALLOCATABLE.firstOrNull { it !in roster }

    /**
     * [roster] plus one new account, or null when it is full.
     *
     * Appends, so the new account is the last switch item - nearest the thumb, which is where a
     * just-added account is most likely to be wanted.
     */
    fun add(roster: List<Account>): List<Account>? =
        nextId(roster)?.let { roster + it }

    /**
     * [roster] without [account], or null when that is not allowed.
     *
     * Refused for an account that is not in the roster, and for the last one standing: an empty
     * roster has no account to bind a WebView to, and the recovery would be a reinstall - the one
     * operation that destroys every remaining login.
     */
    fun remove(roster: List<Account>, account: Account): List<Account>? {
        if (account !in roster || roster.size <= 1) return null
        return roster - account
    }

    /**
     * [requested] when the roster still holds it, otherwise the account to fall back to.
     *
     * Two callers, one question. A launcher shortcut or an intent extra can name an account that
     * has since been removed, and a stored "last account" can too; either way the app opens the
     * first account rather than binding a WebView to a profile no longer on the roster.
     */
    fun resolve(roster: List<Account>, requested: Account?): Account =
        requested?.takeIf { it in roster } ?: first(roster)

    /** The account a launch lands on when nothing else selects one. */
    fun first(roster: List<Account>): Account = roster.firstOrNull() ?: Account.DEFAULT
}
