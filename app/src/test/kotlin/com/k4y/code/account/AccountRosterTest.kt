package com.k4y.code.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The roster rules, tested where they live.
 *
 * `AccountStore` is the only thing that reads and writes the stored string, and it needs a
 * `Context` this module cannot give it (no Robolectric here). So every decision it would have
 * made inline lives in [AccountRoster] instead, and this is the suite that holds those decisions
 * to their contract. The one that matters most is the migration: an install that predates the
 * multi-account change has no stored roster, and what it gets back has to be exactly the two
 * accounts whose profile directories are already on the device.
 */
class AccountRosterTest {

    /**
     * THE MIGRATION. Not a default-value formality.
     *
     * Ben's phone has `acct_a` and `acct_b` on disk, both signed in, with no backup and no way to
     * re-auth except typing credentials on a phone. The update that adds this code writes no
     * preference, so the very first read of the roster on the new build is this call with a null.
     * Anything other than both accounts here strands a live login: the profile stays on disk and
     * nothing in the UI can reach it.
     */
    @Test
    fun `an install with no stored roster keeps the two accounts it already had`() {
        assertEquals(listOf(Account.A, Account.B), AccountRoster.parse(null))
        assertEquals(listOf("acct_a", "acct_b"), AccountRoster.parse(null).map { it.profileName })
    }

    @Test
    fun `a roster round-trips through its stored form`() {
        val roster = listOf(Account.A, Account("c"), Account.B)
        assertEquals("a,c,b", AccountRoster.serialize(roster))
        assertEquals(roster, AccountRoster.parse(AccountRoster.serialize(roster)))
    }

    /** Order is the order the switch items appear in, so it is not the parser's to normalise. */
    @Test
    fun `parsing preserves roster order`() {
        assertEquals(listOf(Account("d"), Account.A, Account("c")), AccountRoster.parse("d,a,c"))
    }

    /**
     * Read on the launch path. A stray character in a preference file must cost the entry it is
     * in and nothing else - an app that refuses to start is strictly worse than one that starts
     * with the accounts it could still recognise.
     */
    @Test
    fun `parsing drops entries it cannot recognise and keeps the rest`() {
        assertEquals(listOf(Account.A, Account.B), AccountRoster.parse("a,ZZ,,b,../x"))
        assertEquals(listOf(Account.A, Account.B), AccountRoster.parse(" a , b "))
    }

    @Test
    fun `parsing drops duplicates`() {
        assertEquals(listOf(Account.A, Account.B), AccountRoster.parse("a,b,a,b,a"))
    }

    /** A roster that parses to nothing is the same situation as no roster at all. */
    @Test
    fun `a roster that parses to nothing falls back to the default`() {
        listOf("", "   ", ",,,", "ZZ,../x,1").forEach {
            assertEquals("parse('$it')", AccountRoster.DEFAULT, AccountRoster.parse(it))
        }
    }

    /** The cap exists because the accent is the only always-visible which-account cue. */
    @Test
    fun `parsing cannot produce more accounts than there are accents`() {
        val tooMany = ('a'..'z').joinToString(",") { it.toString() }
        assertEquals(AccountRoster.MAX_ACCOUNTS, AccountRoster.parse(tooMany).size)
        assertEquals(AccountPalette.MAX, AccountRoster.MAX_ACCOUNTS)
    }

    @Test
    fun `a new account gets the lowest unused id`() {
        assertEquals(Account("c"), AccountRoster.nextId(listOf(Account.A, Account.B)))
        assertEquals(Account.B, AccountRoster.nextId(listOf(Account.A, Account("c"))))
        assertEquals(Account.A, AccountRoster.nextId(emptyList()))
    }

    /**
     * Lowest-unused, so a removed slot comes back. Safe only because removal deletes the WebView
     * profile: a reused id has to name an empty profile, never a leftover session.
     */
    @Test
    fun `removing an account frees its id for the next add`() {
        val roster = listOf(Account.A, Account.B, Account("c"))
        val afterRemoval = requireNotNull(AccountRoster.remove(roster, Account.B))
        assertEquals(listOf(Account.A, Account("c")), afterRemoval)
        assertEquals(Account.B, AccountRoster.nextId(afterRemoval))
        assertEquals(listOf(Account.A, Account("c"), Account.B), AccountRoster.add(afterRemoval))
    }

    @Test
    fun `add appends so the new account is the switch item nearest the thumb`() {
        assertEquals(
            listOf(Account.A, Account.B, Account("c")),
            AccountRoster.add(listOf(Account.A, Account.B)),
        )
    }

    @Test
    fun `add refuses once the roster is full`() {
        var roster = AccountRoster.DEFAULT
        while (roster.size < AccountRoster.MAX_ACCOUNTS) {
            roster = requireNotNull(AccountRoster.add(roster))
        }
        assertEquals(AccountRoster.MAX_ACCOUNTS, roster.size)
        assertEquals(roster.size, roster.distinct().size)
        assertNull(AccountRoster.nextId(roster))
        assertNull(AccountRoster.add(roster))
    }

    /**
     * An empty roster has no account to bind a WebView to, and the only recovery from one would be
     * a reinstall - the single operation that destroys every login the app holds.
     */
    @Test
    fun `remove refuses the last account standing`() {
        assertNull(AccountRoster.remove(listOf(Account.A), Account.A))
    }

    @Test
    fun `remove refuses an account that is not on the roster`() {
        assertNull(AccountRoster.remove(listOf(Account.A, Account.B), Account("c")))
    }

    /**
     * A pinned launcher shortcut and a stored last-account both outlive the account they name.
     * Resolving them against the roster is what stops a removed account being reopened.
     */
    @Test
    fun `resolve returns the requested account only while the roster still holds it`() {
        val roster = listOf(Account.A, Account("c"))
        assertEquals(Account("c"), AccountRoster.resolve(roster, Account("c")))
        assertEquals(Account.A, AccountRoster.resolve(roster, Account.B))
        assertEquals(Account.A, AccountRoster.resolve(roster, null))
    }

    @Test
    fun `first falls back to the default account rather than throwing on an empty roster`() {
        assertEquals(Account("c"), AccountRoster.first(listOf(Account("c"), Account.A)))
        assertEquals(Account.DEFAULT, AccountRoster.first(emptyList()))
    }

    /**
     * The separator has to be a character [Account.fromId] cannot admit, or an id could carry a
     * second id inside it and the stored form would no longer be unambiguous.
     */
    @Test
    fun `the stored separator can never appear inside an id`() {
        assertTrue(AccountRoster.serialize(AccountRoster.DEFAULT).contains(","))
        assertNull(Account.fromId(","))
        AccountRoster.parse(('a'..'z').joinToString(",") { it.toString() })
            .forEach { assertTrue("id '${it.id}' must not contain the separator", !it.id.contains(",")) }
    }
}
