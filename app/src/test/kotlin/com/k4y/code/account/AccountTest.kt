package com.k4y.code.account

import com.k4y.code.TestAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTest {

    /**
     * A GOLDEN PIN, not a tautology.
     *
     * `profileName` is the directory name the WebView layer uses for that account's cookie jar,
     * localStorage and service workers. Changing how it is derived does not migrate anything:
     * it silently creates a fresh empty profile, which reads to the user as "the app logged me
     * out". There is no recovery except changing it back.
     *
     * `id` is the same kind of promise for SharedPreferences keys and intent extras.
     *
     * This survived the enum becoming a value class, which is the whole point: the two accounts
     * already on Ben's phone must come out of the new derivation byte-identical.
     *
     * So if this test fails, the correct fix is almost never to update the expected value.
     */
    @Test
    fun `profile names and ids are permanent on-disk identifiers`() {
        assertEquals("a", Account.A.id)
        assertEquals("acct_a", Account.A.profileName)
        assertEquals("b", Account.B.id)
        assertEquals("acct_b", Account.B.profileName)
        assertEquals("acct_c", Account("c").profileName)
    }

    @Test
    fun `slot labels are the ones the shortcut and recents card fall back to`() {
        assertEquals("K4y Code · A", Account.A.label)
        assertEquals("K4y Code · B", Account.B.label)
        assertEquals("K4y Code · C", Account("c").label)
    }

    /**
     * An id is concatenated into a WebView profile directory name and into preference keys, so
     * the shape check is a containment boundary and not a formality: `..`, a separator, or an
     * empty string reaching [Account.profileName] would name something that is not this
     * account's profile. Everything that can carry an id from outside the app - an intent extra,
     * a pinned launcher shortcut, a stored preference - goes through [Account.fromId].
     */
    @Test
    fun `fromId admits single lowercase letters and nothing else`() {
        ('a'..'z').forEach { assertEquals(Account(it.toString()), Account.fromId(it.toString())) }
        listOf(null, "", " ", "A", "ab", "1", "a1", "acct_a", "a,b", "../b", "a/b", "a b", "·")
            .forEach { assertNull("fromId($it) must be rejected", Account.fromId(it)) }
    }

    @Test
    fun `fromId round-trips every id the roster can allocate`() {
        var roster = emptyList<Account>()
        repeat(AccountRoster.MAX_ACCOUNTS) {
            roster = requireNotNull(AccountRoster.add(roster))
        }
        roster.forEach { assertEquals(it, Account.fromId(it.id)) }
    }

    @Test
    fun `the default account is the one every roster starts with`() {
        assertEquals(Account.A, Account.DEFAULT)
        assertEquals(Account.A, AccountRoster.DEFAULT.first())
    }

    /**
     * TaskDescription rejects a translucent color, and the accent is also painted as an opaque
     * strip. Every accent must therefore be fully opaque, and they must all differ: the color IS
     * the only always-visible cue for which account is on screen, so a repeat would make the
     * status strip, the menu handle, the Recents card and the launcher icon all lie at once.
     *
     * This is why the roster is capped at the palette size rather than at 26.
     */
    @Test
    fun `every account on a full roster has a distinct opaque accent`() {
        var roster = emptyList<Account>()
        repeat(AccountRoster.MAX_ACCOUNTS) {
            roster = requireNotNull(AccountRoster.add(roster))
        }
        assertEquals(AccountRoster.MAX_ACCOUNTS, roster.size)
        roster.forEach { account ->
            assertEquals(
                "${account.id} accent must be fully opaque",
                0xFF,
                (account.accentColor ushr 24) and 0xFF,
            )
        }
        assertEquals(roster.size, roster.map { it.accentColor }.toSet().size)
    }

    /** The two accents that already exist on the device must not be repainted by an update. */
    @Test
    fun `the first two accents are the ones accounts A and B already wear`() {
        assertEquals(0xFFD97757.toInt(), Account.A.accentColor)
        assertEquals(0xFF6C6CE5.toInt(), Account.B.accentColor)
        assertNotEquals(Account.A.accentColor, Account.B.accentColor)
    }

    /**
     * The seeded flags are only worth seeding if the keys really are the ones the userscript
     * reads. This mattered when the menu could toggle them and it matters more now that it
     * cannot: a renamed flag no longer shows up as a menu item that does nothing, it just
     * silently seeds a name the script never looks at.
     */
    @Test
    fun `every module flag key exists in the bundled userscript`() {
        val script = TestAssets.text("claude-code-mobile.user.js")
        AccountStore.MODULE_FLAG_KEYS.forEach { key ->
            assertTrue("flag '$key' is not mentioned in the bundled userscript", script.contains(key))
        }
    }

    /**
     * What replaced the per-account stored map when the menu checkboxes were removed: every known
     * module, seeded on. A key that fell out of [AccountStore.MODULE_FLAGS_ON] would be absent
     * from the page's `__ccmFlags`, and the userscript's own absent-key default is what would
     * decide its fate instead - which is the same value today, and need not stay so.
     */
    @Test
    fun `every module flag is seeded on`() {
        assertEquals(6, AccountStore.MODULE_FLAG_KEYS.size)
        assertEquals(
            AccountStore.MODULE_FLAG_KEYS.size,
            AccountStore.MODULE_FLAG_KEYS.toSet().size,
        )
        assertEquals(AccountStore.MODULE_FLAG_KEYS.toSet(), AccountStore.MODULE_FLAGS_ON.keys)
        AccountStore.MODULE_FLAG_KEYS.forEach { key ->
            assertTrue("flag '$key' is not seeded on", AccountStore.MODULE_FLAGS_ON[key] == true)
        }
    }
}
