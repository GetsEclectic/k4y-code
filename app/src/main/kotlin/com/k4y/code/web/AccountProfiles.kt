package com.k4y.code.web

import android.util.Log
import androidx.webkit.ProfileStore
import com.k4y.code.account.Account

/**
 * Deleting the WebView profile behind a removed account.
 *
 * Removing an account has to take its cookie jar with it. Leaving the profile directory on disk
 * would keep a signed-in claude.ai session alive with nothing in the UI pointing at it, and
 * re-adding the id later would silently reopen a session Ben believed he had deleted - the same
 * class of surprise as the app's clear-data warning, from the other direction.
 *
 * This is separated from [com.k4y.code.account.AccountStore] because it needs the WebView layer
 * and that class must not: the roster is pure preferences, testable on the JVM.
 */
object AccountProfiles {

    private const val TAG = "K4yCode"

    /**
     * Deletes [account]'s profile, returning whether the data is gone.
     *
     * False every way it can fail, and none of them is a crash:
     *
     * - No `MULTI_PROFILE` support, so there was never a per-account profile to delete. The
     *   account's session lives in the shared default profile, which must NOT be deleted here -
     *   that is every other account's session too.
     * - `ProfileStore.deleteProfile` throws `IllegalStateException` for a profile currently bound
     *   to a live WebView. The caller only ever removes an account other than the loaded one, so
     *   this is a guard against a future caller rather than an expected path.
     * - `IllegalArgumentException` for the default profile, which no account id can name.
     *
     * The caller decides what a false means. Today it means "say so and leave the roster alone",
     * because a roster entry with a live profile behind it is recoverable and the reverse is not.
     */
    fun delete(account: Account, capabilities: WebViewCapabilities): Boolean {
        if (!capabilities.multiProfile) {
            Log.w(TAG, "cannot delete ${account.profileName}: this WebView has no profile support")
            return false
        }
        return runCatching { ProfileStore.getInstance().deleteProfile(account.profileName) }
            .onFailure { Log.w(TAG, "deleting ${account.profileName} failed", it) }
            .getOrDefault(false)
    }
}
