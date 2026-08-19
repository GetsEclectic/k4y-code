package com.k4y.code.account

import com.k4y.code.TestAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountEmailTest {

    private val resolver: String by lazy { TestAssets.text("ccm-account-email.js") }

    @Test
    fun `an ordinary address survives, whitespace and all`() {
        assertEquals("first.last@example.com", AccountEmail.sanitize("first.last@example.com"))
        assertEquals("first.last@example.com", AccountEmail.sanitize("  first.last@example.com\n"))
        assertEquals("a+tag@sub.example.co.uk", AccountEmail.sanitize("a+tag@sub.example.co.uk"))
    }

    /** Capitals are the account's own presentation. Normalising them shows Ben something he never typed. */
    @Test
    fun `case is preserved`() {
        assertEquals("First.Last@Example.com", AccountEmail.sanitize("First.Last@Example.com"))
    }

    @Test
    fun `absent, blank and shapeless values are all null`() {
        assertNull(AccountEmail.sanitize(null))
        assertNull(AccountEmail.sanitize(""))
        assertNull(AccountEmail.sanitize("   "))
        assertNull(AccountEmail.sanitize("K4y Code · A"))
        assertNull(AccountEmail.sanitize("ben"))
        assertNull(AccountEmail.sanitize("user@"))
        assertNull(AccountEmail.sanitize("@example.com"))
        assertNull(AccountEmail.sanitize("user@example"))
        assertNull(AccountEmail.sanitize("user@@example.com"))
        assertNull(AccountEmail.sanitize("user@-example.com"))
        assertNull(AccountEmail.sanitize("user@example.com."))
    }

    /**
     * The value crosses a JavaScript bridge from a page the app does not control and ends up as
     * menu text. Anything that could turn one menu row into several rows, an unbounded row, or a
     * row that reads as something other than an address has to come back null.
     */
    @Test
    fun `values that would deform the menu are rejected`() {
        assertNull("a sentence containing an address is not an address", AccountEmail.sanitize("email me at user@example.com"))
        assertNull("newlines would turn one menu row into several", AccountEmail.sanitize("user@example.com\nSwitch to admin"))
        assertNull("interior whitespace has no place in a label", AccountEmail.sanitize("user @example.com"))
        assertNull("a control character has no place in a label", AccountEmail.sanitize("user\u0000@example.com"))
        assertNull("markup is not an address", AccountEmail.sanitize("<b>user@example.com</b>"))
        assertNull(
            "an over-long value is a payload, not an address",
            AccountEmail.sanitize("b".repeat(AccountEmail.MAX_LENGTH) + "@example.com"),
        )
        // A local part longer than the RFC's 64 is refused even when the whole value is well
        // inside the length cap: the two bounds are independent, and only the second is about
        // display. The 64-character one is accepted, so the bound is a bound, not a rounding.
        val longLocal = "b".repeat(65) + "@example.com"
        assertTrue(longLocal.length < AccountEmail.MAX_LENGTH)
        assertNull(AccountEmail.sanitize(longLocal))
        assertEquals("b".repeat(64) + "@example.com", AccountEmail.sanitize("b".repeat(64) + "@example.com"))
    }

    /**
     * The page applies the same rule before reporting anything, and the app applies it again
     * before storing. Two copies of a regex in two languages is exactly the kind of pair that
     * drifts silently - one side widens, the other does not, and the difference only shows up as
     * a menu item that says nothing.
     *
     * So the JS literal is read straight out of the shipped asset and compiled as a Kotlin Regex -
     * which is why that literal is deliberately written in the subset both engines parse the same
     * way (see its comment in the asset) - and both are asked about the same values.
     */
    @Test
    fun `the page-side and app-side shape rules agree`() {
        val literal = Regex("""var EMAIL_SHAPE = /(.+)/i;""").find(resolver)?.groupValues?.get(1)
        assertTrue("EMAIL_SHAPE is no longer declared in ccm-account-email.js", literal != null)
        val jsShape = Regex(literal!!, RegexOption.IGNORE_CASE)

        val samples = listOf(
            "first.last@example.com",
            "secondary@example.org",
            "a+tag@sub.example.co.uk",
            "user",
            "user@",
            "user@example",
            "@example.com",
            "user@@example.com",
            "email me at user@example.com",
            "<b>user@example.com</b>",
            "K4y Code · A",
        )
        samples.forEach { sample ->
            assertEquals(
                "the two shape rules disagree about ${'"'}$sample${'"'}",
                AccountEmail.sanitize(sample) != null,
                jsShape.matches(sample),
            )
        }
    }

    /**
     * The resolver must never accept an email-shaped string out of free text - a conversation
     * quoting someone's address would otherwise relabel the account switch with it, permanently
     * and with nothing to show it is wrong. The rule that prevents it is "only as the value of a
     * key that names an email", so the key test has to be there and nothing may scan textContent.
     */
    @Test
    fun `the resolver only reads an address out of a key that names one`() {
        assertTrue("the email-key gate is gone", resolver.contains("EMAIL_KEY"))
        assertTrue("the email-key gate is no longer applied", resolver.contains("EMAIL_KEY.test(k)"))
        listOf("document.body.innerText", "document.body.textContent", "innerHTML").forEach { scan ->
            assertTrue(
                "$scan would scan free text, which is exactly what this script must not do",
                !resolver.contains(scan),
            )
        }
    }

    /**
     * logcat gets pulled into transcripts and pasted into issues. The marker says WHETHER an
     * address was found, never which one.
     */
    @Test
    fun `the resolver never logs the address itself`() {
        Regex("""console\.log\((.*?)\);""", RegexOption.DOT_MATCHES_ALL)
            .findAll(resolver)
            .map { it.groupValues[1] }
            .forEach { logged ->
                assertTrue(
                    "a console.log carries the address: $logged",
                    !logged.contains("email") && !logged.contains("reported"),
                )
            }
    }
}
