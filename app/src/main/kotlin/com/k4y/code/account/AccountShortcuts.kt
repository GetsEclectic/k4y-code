package com.k4y.code.account

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.k4y.code.R

/**
 * The long-press-the-launcher-icon shortcuts, one per account.
 *
 * ## Why these are dynamic rather than the two static ones they replaced
 *
 * `shortcuts.xml` held exactly two `<shortcut>` elements, one per account, with the account
 * baked into a private action string - because a static `<intent>` has no documented `<extra>`
 * support. A roster that can hold any number of accounts cannot be expressed that way at all:
 * the launcher would keep offering A and B and nothing else, and every account past the second
 * would be unreachable from the one surface this app exists to make fast.
 *
 * Dynamic shortcuts are built from real `Intent`s, so the account travels as a plain extra and
 * the private-action workaround is gone. `MainActivity` still resolves those actions, purely so
 * a shortcut a user PINNED under the old build keeps working.
 *
 * ## The launcher's cap is real and is not silent
 *
 * `getMaxShortcutCountPerActivity` is 5 on most launchers, well below
 * [AccountRoster.MAX_ACCOUNTS]. Past that the list is truncated in roster order - the accounts
 * added first keep their shortcut, so the position of an existing one never moves - and the
 * truncation is logged rather than swallowed. Every account is still one tap from the in-app
 * menu, which is the surface that actually scales.
 */
object AccountShortcuts {

    private const val TAG = "K4yCode"

    /** The adaptive-icon canvas, in dp. Matches `ic_launcher.xml` and the alien glyph's own. */
    private const val ICON_DP = 108

    /** Extra carrying the account id. Mirrors `MainActivity.EXTRA_ACCOUNT`. */
    const val EXTRA_ACCOUNT: String = "account"

    /**
     * Republishes the shortcut list for [accounts].
     *
     * [nameOf] resolves the label the same way the menu does - the address when one is known,
     * the slot label otherwise - so the launcher and the switch items never disagree about what
     * an account is called.
     *
     * Best-effort by design: a launcher that rejects the call, or a device with shortcuts
     * disabled, must not take the app down on the launch path. The failure costs a shortcut,
     * and every account remains reachable from the menu.
     */
    fun publish(context: Context, accounts: List<Account>, nameOf: (Account) -> String) {
        runCatching {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(1)
            if (accounts.size > max) {
                Log.i(
                    TAG,
                    "launcher allows $max shortcuts; publishing the first $max of " +
                        "${accounts.size} accounts (all of them stay in the app menu)",
                )
            }
            val shortcuts = accounts.take(max).map { account ->
                ShortcutInfoCompat.Builder(context, shortcutId(account))
                    .setShortLabel(account.id.uppercase())
                    .setLongLabel(nameOf(account))
                    .setIcon(icon(context, account))
                    .setIntent(intent(context, account))
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }.onFailure { Log.w(TAG, "publishing account shortcuts failed", it) }
    }

    /**
     * Stable per-account id, so a republish updates a shortcut in place instead of reordering
     * the launcher's list under a thumb that has learned where each one is.
     */
    fun shortcutId(account: Account): String = "account_${account.id}"

    private fun intent(context: Context, account: Account): Intent =
        Intent(Intent.ACTION_VIEW)
            .setClassName(context, "com.k4y.code.MainActivity")
            .putExtra(EXTRA_ACCOUNT, account.id)
            // Explicit component plus an ACTION_VIEW with no data: nothing outside the app can
            // match it, and ShortcutInfo requires an action to be set at all.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * The account's icon: its accent as the adaptive background with the white alien glyph on
     * top, which is exactly what the two static shortcut icons were - drawn at runtime because
     * a per-account resource cannot exist for an account that did not exist at build time.
     */
    private fun icon(context: Context, account: Account): IconCompat {
        val size = (ICON_DP * context.resources.displayMetrics.density).toInt().coerceAtLeast(ICON_DP)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(account.accentColor)
        ContextCompat.getDrawable(context, R.drawable.ic_alien_glyph)?.apply {
            setBounds(0, 0, size, size)
            draw(canvas)
        }
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }
}
