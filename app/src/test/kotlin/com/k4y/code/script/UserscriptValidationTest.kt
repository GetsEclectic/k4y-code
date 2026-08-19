package com.k4y.code.script

import com.k4y.code.TestAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserscriptValidationTest {

    private val bundled: String by lazy { TestAssets.text(BUNDLED_ASSET) }

    /**
     * The gate that matters: the actual file in `src/main/assets` is accepted. If a
     * `tools/sync-bundled-userscript.sh` run ever pulls something the app would refuse to load,
     * it fails here, in seconds, and not on the phone.
     */
    @Test
    fun `the real bundled userscript validates`() {
        val result = UserscriptValidator.validate(bundled)
        assertTrue(
            "bundled userscript rejected: $result",
            result is UserscriptValidator.Result.Valid,
        )
        val version = (result as UserscriptValidator.Result.Valid).version
        assertNotNull(UserscriptVersion.parse(version))
        // Whatever the current version is, it is a 1.x well past the string-compare trap. That
        // is asserted rather than pinned to an exact number so a routine sync does not have to
        // touch this test.
        assertTrue("unexpected bundled version $version", UserscriptVersion.isNewer(version, "1.100.0"))
    }

    @Test
    fun `the bundled userscript is the size we expect`() {
        val bytes = TestAssets.file(BUNDLED_ASSET).length()
        assertTrue(
            "bundled userscript is $bytes bytes, outside the validator's accepted range",
            bytes > UserscriptValidator.MIN_BYTES && bytes < UserscriptValidator.MAX_BYTES,
        )
    }

    /**
     * The realistic failure: a captive portal, a proxy error, or a GitHub 404 page. It is
     * HTML, it is small, and writing it over `current.js` would silently brick the app.
     */
    @Test
    fun `an HTML error page is rejected`() {
        val html = "<!DOCTYPE html>\n<html><body>404: Not Found</body></html>\n"
        val padded = html + " ".repeat(UserscriptValidator.MIN_BYTES)
        val result = UserscriptValidator.validate(padded)
        assertInvalid(result, "does not start with")
    }

    @Test
    fun `a truncated download is rejected`() {
        val truncated = bundled.take(1000)
        assertInvalid(UserscriptValidator.validate(truncated), "too small")
    }

    @Test
    fun `an absurdly large body is rejected`() {
        val huge = bundled + "\n// " + "x".repeat(UserscriptValidator.MAX_BYTES)
        assertInvalid(UserscriptValidator.validate(huge), "too large")
    }

    @Test
    fun `a script without an at-version is rejected`() {
        val stripped = bundled.replace(Regex("""(?m)^//\s*@version\s+\S+\s*$"""), "// @version")
        assertInvalid(UserscriptValidator.validate(stripped), "@version")
    }

    @Test
    fun `a script matching some other site is rejected`() {
        val rehomed = bundled.replace("https://claude.ai/code", "https://example.com/code")
        assertInvalid(UserscriptValidator.validate(rehomed), "@match")
    }

    /**
     * A body that is the right size and has a plausible header but is not a userscript. Size
     * alone is not evidence; the header is checked too.
     */
    @Test
    fun `a large non-userscript body is rejected`() {
        val body = "// just some javascript\n" + "// filler\n".repeat(20_000)
        assertInvalid(UserscriptValidator.validate(body), "does not start with")
    }

    @Test
    fun `a UTF-8 BOM in front of the header is forgiven`() {
        val withBom = "\uFEFF" + bundled
        assertTrue(UserscriptValidator.validate(withBom) is UserscriptValidator.Result.Valid)
    }

    /**
     * `byteSize` is passed separately so the updater can report the bytes it actually received.
     * The validator has to honour that rather than silently re-measuring the decoded string.
     */
    @Test
    fun `an explicit byte size overrides the decoded length`() {
        assertInvalid(UserscriptValidator.validate(bundled, byteSize = 10), "too small")
    }

    @Test
    fun `readVersion refuses a non-numeric version`() {
        val prerelease = bundled.replace(
            Regex("""(?m)^//\s*@version\s+\S+\s*$"""),
            "// @version      2.0.0-beta1",
        )
        assertNull(UserscriptValidator.readVersion(prerelease))
    }

    @Test
    fun `readVersion agrees with validate on the bundled script`() {
        val fromValidate = UserscriptValidator.validate(bundled)
        assertEquals(
            (fromValidate as UserscriptValidator.Result.Valid).version,
            UserscriptValidator.readVersion(bundled),
        )
    }

    private fun assertInvalid(result: UserscriptValidator.Result, reasonContains: String) {
        assertTrue("expected Invalid, got $result", result is UserscriptValidator.Result.Invalid)
        val reason = (result as UserscriptValidator.Result.Invalid).reason
        assertTrue("reason '$reason' does not mention '$reasonContains'", reason.contains(reasonContains))
    }

    private companion object {
        const val BUNDLED_ASSET = "claude-code-mobile.user.js"
    }
}
