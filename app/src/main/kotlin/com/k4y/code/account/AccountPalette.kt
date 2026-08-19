package com.k4y.code.account

/**
 * The accent color each account slot wears.
 *
 * The color is the only always-visible cue for which account is on screen: it paints the strip
 * behind the status bar, the fallback menu handle, the Recents card and the launcher shortcut
 * icon. Two accounts wearing the same color would make all four of those lie, which is why
 * [MAX] is set to the palette size rather than to 26 - the roster cannot outgrow the palette,
 * so [colorFor] never has to wrap and every account on the device is always distinctly colored.
 *
 * The first two entries are the exact colors accounts A and B have worn since the app shipped, so
 * an update does not repaint anything Ben already recognises. The first one has a resource copy
 * (`@color/account_a_accent`) only because the launcher icon is resolved by the framework before
 * any of our code runs; this object is the source of truth for all twelve.
 *
 * All entries are fully opaque, and that is load-bearing rather than stylistic:
 * `ActivityManager.TaskDescription` rejects a translucent color outright.
 */
object AccountPalette {

    /**
     * Twelve distinct opaque accents, chosen to stay separable on both the light and the dark
     * window background and to survive being reduced to a 5dp pill.
     */
    val COLORS: List<Int> = listOf(
        0xFFD97757.toInt(), // a - Claude coral, the original account A accent
        0xFF6C6CE5.toInt(), // b - indigo, the original account B accent
        0xFF3FA37A.toInt(), // c - green
        0xFFC7508E.toInt(), // d - magenta
        0xFF2E8FC4.toInt(), // e - blue
        0xFFCE9B29.toInt(), // f - amber
        0xFF8A62C8.toInt(), // g - violet
        0xFF4FA8A8.toInt(), // h - teal
        0xFFB5544A.toInt(), // i - brick
        0xFF6F8F3F.toInt(), // j - olive
        0xFFA66BAE.toInt(), // k - orchid
        0xFF5B7FBF.toInt(), // l - slate blue
    )

    /** How many accounts can exist at once. One per palette entry - see the object KDoc. */
    val MAX: Int = COLORS.size

    /**
     * The accent for [account], by the position of its id letter in the alphabet.
     *
     * Position rather than roster index, so a color belongs to a SLOT and not to an ordinal:
     * removing the first account must not repaint every account below it. Total by construction
     * for every id [Account.fromId] admits - anything past the palette wraps, which the roster
     * cap means cannot happen in practice but which keeps this function total anyway.
     */
    fun colorFor(account: Account): Int {
        val index = account.id[0] - 'a'
        return COLORS[Math.floorMod(index, COLORS.size)]
    }
}
