package com.k4y.code.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserscriptVersionTest {

    /**
     * The bug this whole class exists to prevent. A string compare puts "1.133.0" BEFORE
     * "1.99.0", so an app that compared versions as strings would treat every release after
     * 1.99.0 as a downgrade and never update again. The userscript is already at 1.133.x, so
     * this is not hypothetical.
     */
    @Test
    fun `133 is newer than 99 despite sorting before it as a string`() {
        assertTrue("1.133.0" < "1.99.0")
        assertTrue(UserscriptVersion.isNewer("1.133.0", "1.99.0"))
        assertFalse(UserscriptVersion.isNewer("1.99.0", "1.133.0"))
    }

    @Test
    fun `newer requires strictly greater`() {
        assertFalse(UserscriptVersion.isNewer("1.133.0", "1.133.0"))
        assertTrue(UserscriptVersion.isNewer("1.133.1", "1.133.0"))
        assertFalse(UserscriptVersion.isNewer("1.132.9", "1.133.0"))
    }

    @Test
    fun `missing trailing components read as zero`() {
        assertEquals(0, UserscriptVersion.compare("1.2", "1.2.0"))
        assertEquals(0, UserscriptVersion.compare("1", "1.0.0.0"))
        assertTrue(UserscriptVersion.isNewer("1.2.1", "1.2"))
        assertFalse(UserscriptVersion.isNewer("1.2", "1.2.1"))
    }

    @Test
    fun `leading zeros compare numerically`() {
        assertEquals(0, UserscriptVersion.compare("1.007.0", "1.7.0"))
    }

    @Test
    fun `comparison orders components left to right`() {
        assertTrue(UserscriptVersion.compare("2.0.0", "1.999.999") > 0)
        assertTrue(UserscriptVersion.compare("1.0.0", "1.0.1") < 0)
    }

    @Test
    fun `unparseable versions do not parse`() {
        assertNull(UserscriptVersion.parse(null))
        assertNull(UserscriptVersion.parse(""))
        assertNull(UserscriptVersion.parse("   "))
        assertNull(UserscriptVersion.parse("1.2.3-beta"))
        assertNull(UserscriptVersion.parse("v1.2.3"))
        assertNull(UserscriptVersion.parse("1..2"))
        assertNull(UserscriptVersion.parse("1.2.x"))
        assertNull(UserscriptVersion.parse("<!DOCTYPE html>"))
    }

    @Test
    fun `whitespace around a version is tolerated`() {
        assertEquals(listOf(1, 133, 0), UserscriptVersion.parse("  1.133.0 "))
    }

    /**
     * Unparseable never wins. An update whose version we cannot order is refused rather than
     * guessed at, in either direction.
     */
    @Test
    fun `unparseable never counts as newer`() {
        assertFalse(UserscriptVersion.isNewer("1.2.3-beta", "1.0.0"))
        assertFalse(UserscriptVersion.isNewer("1.0.0", "garbage"))
        assertFalse(UserscriptVersion.isNewer(null, "1.0.0"))
        assertFalse(UserscriptVersion.isNewer("1.0.0", null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `compare refuses an unparseable version rather than guessing`() {
        UserscriptVersion.compare("1.0.0", "not-a-version")
    }
}
