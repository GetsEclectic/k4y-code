package com.k4y.code

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.StrictMode
import android.util.Log
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.k4y.code.account.Account
import com.k4y.code.account.AccountRoster
import com.k4y.code.account.AccountShortcuts
import com.k4y.code.account.AccountStore
import com.k4y.code.script.ScriptAssembler
import com.k4y.code.script.UserscriptRepository
import com.k4y.code.script.UserscriptUpdater
import com.k4y.code.ui.AccountEntry
import com.k4y.code.ui.CcmShell
import com.k4y.code.ui.HANDLE_DESCRIPTION
import com.k4y.code.ui.ShellActions
import com.k4y.code.ui.ShellDialog
import com.k4y.code.ui.ShellState
import com.k4y.code.ui.theme.K4yCodeTheme
import com.k4y.code.web.AccountProfiles
import com.k4y.code.web.CcmWebChromeClient
import com.k4y.code.web.MenuBridge
import com.k4y.code.web.ResumePoint
import com.k4y.code.web.UrlPolicy
import com.k4y.code.web.ViewportTuning
import com.k4y.code.web.WebViewCapabilities
import com.k4y.code.web.WebViewFactory
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import java.io.File

/**
 * The whole app: one activity holding one WebView, bound to one account.
 *
 * ## Why an account switch is a full activity recreate
 *
 * `WebViewCompat.setProfile()` can only be called on a WebView that has never had a profile
 * read or set, never run JavaScript and never navigated. There is no API to re-point a live
 * WebView at a different cookie jar, so "switch account" necessarily means "build a new
 * WebView", and the cleanest way to guarantee a genuinely fresh one - with fresh clients, a
 * fresh Compose tree and no stale state anywhere - is `recreate()`.
 */
class MainActivity : ComponentActivity() {

    private lateinit var store: AccountStore
    private lateinit var repository: UserscriptRepository
    private lateinit var capabilities: WebViewCapabilities
    /**
     * The account this instance is bound to, resolved in [onCreate] before anything reads it.
     *
     * A nullable backing field with a throwing accessor rather than `lateinit`, which Kotlin does
     * not allow on a value-class property. Giving the field a plain default instead would be the
     * wrong repair: a read before [onCreate] resolved the real account would silently hand out
     * account A and bind a WebView to the wrong cookie jar, which is exactly what `lateinit` was
     * there to turn into a crash.
     */
    private var resolvedAccount: Account? = null

    private var account: Account
        get() = requireNotNull(resolvedAccount) { "account read before onCreate resolved it" }
        set(value) {
            resolvedAccount = value
        }

    /**
     * The accounts that exist, read once per launch.
     *
     * Held rather than re-read because it is consulted on every state rebuild, and because a
     * removal has to update it and the shell in the same step - the shell is what tells the user
     * the account is gone.
     */
    private lateinit var roster: List<Account>

    private var webView: WebView? = null
    private var pendingFileCallback: ((Array<Uri>?) -> Unit)? = null
    private var pendingPermissionCallback: ((Boolean) -> Unit)? = null

    private var shellState by mutableStateOf<ShellState?>(null)

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            webView?.takeIf { it.canGoBack() }?.goBack()
        }
    }

    private val openDocuments =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val callback = pendingFileCallback
            pendingFileCallback = null
            // An empty list is what a cancel looks like here, and the page's <input type="file">
            // stays wedged forever unless it is answered - so null, always, exactly once.
            callback?.invoke(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
        }

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val callback = pendingPermissionCallback
            pendingPermissionCallback = null
            callback?.invoke(grants.isNotEmpty() && grants.values.all { it })
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        store = AccountStore(this)
        capabilities = WebViewCapabilities.probe(this)
        repository = UserscriptRepository(
            dir = File(filesDir, "userscript"),
            bundled = { assets.open(BUNDLED_ASSET).bufferedReader().use { it.readText() } },
        )

        roster = store.accounts
        account = resolveAccount(intent, savedInstanceState)
        // Without per-account profiles every account would share one cookie jar, so only the
        // first one is bindable: the rest stay on the roster (their profile directories are
        // still on disk, waiting for a WebView update) but nothing can open them.
        if (!capabilities.multipleAccountsAvailable) {
            account = AccountRoster.first(roster)
        }
        store.lastAccount = account
        onBackPressedDispatcher.addCallback(this, backCallback)
        applyTaskDescription()

        // Reading ~212KB off internal storage takes single-digit milliseconds. Doing it inline
        // here, rather than asynchronously, is what makes the ordering in WebViewFactory
        // trivially correct: the scripts are in hand before the WebView exists.
        // allowThreadDiskReads() returns the POLICY IT REPLACED, and ThreadPolicy is not
        // Closeable, so the restore is explicit rather than a use {} block.
        val previousThreadPolicy = StrictMode.allowThreadDiskReads()
        val loaded = try {
            repository.current()
        } finally {
            StrictMode.setThreadPolicy(previousThreadPolicy)
        }
        val scripts = ScriptAssembler.assemble(
            preludeTemplate = readAsset(PRELUDE_ASSET),
            userscript = loaded.text,
            markerTemplate = readAsset(MARKER_ASSET),
            accountEmailScript = readAsset(ACCOUNT_EMAIL_ASSET),
            menuButtonTemplate = readAsset(MENU_BUTTON_ASSET),
            flagsJson = ScriptAssembler.flagsJson(AccountStore.MODULE_FLAGS_ON),
            version = loaded.version,
            accentCss = cssColor(account.accentColor),
            menuLabel = HANDLE_DESCRIPTION,
        )

        // Only restore WebView state that belongs to THIS account. A recreate() triggered by an
        // account switch still carries the outgoing account's saved bundle, and replaying it
        // into the incoming account's WebView would show one account's history under the
        // other's cookie jar.
        val restorable = savedInstanceState
            ?.takeIf { it.getString(KEY_ACCOUNT) == account.id }

        // Viewport knobs are overridable per launch so the emulator can sweep the combinations
        // from one build and measure each against the bundled fixture, instead of costing a
        // rebuild per guess. An absent extra leaves the shipped default alone.
        val tuning = ViewportTuning.of(
            wideViewPort = intent?.booleanExtraOrNull(ViewportTuning.EXTRA_WIDE_VIEW_PORT),
            overviewMode = intent?.booleanExtraOrNull(ViewportTuning.EXTRA_OVERVIEW_MODE),
            matchParent = intent?.booleanExtraOrNull(ViewportTuning.EXTRA_MATCH_PARENT),
        )

        // "1" keeps the original fixture; "nodock" selects the one with no control row, which is
        // how the emulator reaches the native pill at all (see nodock.html's own comment). Any
        // other value is not a self-test launch, so an unrecognised extra opens the real app
        // rather than silently picking a fixture.
        val selftestPage = when (intent?.getStringExtra(EXTRA_SELFTEST)) {
            "1" -> SELFTEST_URL
            SELFTEST_NODOCK -> SELFTEST_NODOCK_URL
            else -> null
        }
        val startUrl = when {
            selftestPage != null -> selftestPage
            // ResumePoint.startUrl, not a bare `?:` - a build older than this one could have
            // stored https://claude.ai/new, and opening there is the blank-page bug itself.
            else -> ResumePoint.startUrl(store.lastUrl(account))
        }

        val built = WebViewFactory.build(
            activity = this,
            account = account,
            capabilities = capabilities,
            scripts = scripts,
            savedState = restorable,
            startUrl = startUrl,
            tuning = tuning,
            callbacks = WebViewFactory.Callbacks(
                onExternalUrl = ::openExternally,
                onGoogleSignInBlocked = ::explainGoogleSignIn,
                onLoadError = { message -> shellState = shellState?.copy(loadError = message) },
                onPageStateChanged = { view -> backCallback.isEnabled = view.canGoBack() },
                // Pessimistic on every navigation: the incoming page has not mounted the button
                // yet, and until it says otherwise the fallback handle is the only entry point.
                // Closing the menu is part of the same reset - a dropdown left open over a page
                // that is being replaced is anchored to something that no longer exists.
                onPageStarting = {
                    shellState = shellState?.copy(webMenuMounted = false, menuOpen = false)
                },
                chromeClient = CcmWebChromeClient(
                    openDocuments = { mimeTypes, deliver ->
                        // A second picker request while one is outstanding: answer the first
                        // with null so its input is not left wedged, then take the new one.
                        pendingFileCallback?.invoke(null)
                        pendingFileCallback = deliver
                        runCatching { openDocuments.launch(mimeTypes) }
                            .onFailure {
                                pendingFileCallback = null
                                deliver(null)
                            }
                    },
                    requestPermissions = { permissions, granted ->
                        val missing = permissions.filter {
                            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                        }
                        if (missing.isEmpty()) {
                            granted(true)
                        } else {
                            pendingPermissionCallback?.invoke(false)
                            pendingPermissionCallback = granted
                            runCatching { requestPermissions.launch(missing.toTypedArray()) }
                                .onFailure {
                                    pendingPermissionCallback = null
                                    granted(false)
                                }
                        }
                    },
                    onPopupUrl = ::routePopup,
                ),
            ),
            menuBridge = MenuBridge(
                onOpenMenu = {
                    // Logged, and not only for the emulator gate that greps for it: this is the
                    // one line that distinguishes "the button was never mounted" from "it was
                    // mounted and the tap did not reach the app" when Ben reports a dead control.
                    Log.i(TAG, "CCM_MENU opened=web")
                    shellState = shellState?.copy(menuOpen = true)
                },
                onWebMenuMounted = { mounted ->
                    shellState = shellState?.copy(webMenuMounted = mounted)
                },
                onAccountEmail = ::recordAccountEmail,
            ),
        )
        webView = built.webView
        backCallback.isEnabled = built.webView.canGoBack()

        shellState = ShellState(
            account = account,
            // Every account's address comes out of storage, and only the loaded one is ever
            // updated while the activity lives: the other accounts' WebView profiles are not
            // running, which is exactly why the address had to be persisted rather than asked
            // for on demand.
            accountEmail = store.email(account),
            accounts = accountEntries(),
            userscriptVersion = loaded.version,
            userscriptSource = loaded.source.name.lowercase(),
            multipleAccountsAvailable = capabilities.multipleAccountsAvailable,
            webMenuMounted = false,
            menuOpen = false,
            accountManagerOpen = false,
            pendingRemoval = null,
            banner = buildBanner(built.profileFallback),
            loadError = null,
            dialog = if (!capabilities.multipleAccountsAvailable) MULTI_PROFILE_DIALOG else null,
            status = null,
        )

        publishShortcuts()

        setContent {
            K4yCodeTheme {
                shellState?.let { state ->
                    CcmShell(
                        state = state,
                        actions = shellActions(),
                        webViewProvider = { requireNotNull(webView) },
                    )
                }
            }
        }

        maybeCheckForUserscriptUpdate(force = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val requested = resolveAccount(intent, null)
        if (requested == account) return
        if (!capabilities.multipleAccountsAvailable) {
            shellState = shellState?.copy(dialog = MULTI_PROFILE_DIALOG)
            return
        }
        persistLastUrl()
        store.lastAccount = requested
        // The saved bundle from this recreate belongs to the OUTGOING account; onCreate discards
        // it because its KEY_ACCOUNT will not match the incoming one.
        recreate()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_ACCOUNT, account.id)
        val view = webView ?: return
        if (capabilities.saveState && WebViewFeature.isFeatureSupported(WebViewFeature.SAVE_STATE)) {
            // The cap is the point. An unbounded WebView state bundle - a long claude.ai/code
            // session has a deep history with large page states - is the textbook
            // TransactionTooLargeException, and it kills the app at the moment the system tries
            // to save it. 128KB is well inside the ~1MB Binder budget with room for everything
            // else in the transaction, and forward history is dropped because nothing in this
            // app can reach it after a restore anyway.
            WebViewCompat.saveState(view, outState, 128 * 1024, false)
        } else {
            view.saveState(outState)
        }
    }

    override fun onPause() {
        super.onPause()
        persistLastUrl()
        runCatching { android.webkit.CookieManager.getInstance().flush() }
        webView?.let { view ->
            runCatching { WebViewCompat.getProfile(view).cookieManager.flush() }
        }
        webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onDestroy() {
        // Detach before destroy: AndroidView keeps the WebView parented, and destroying a
        // still-attached WebView is a documented way to crash on some WebView versions.
        pendingFileCallback?.invoke(null)
        pendingFileCallback = null
        webView?.let { view ->
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    /**
     * The live WebView, for instrumentation tests only.
     *
     * `internal` rather than public: androidTest is an associated compilation of the main
     * source set, so it can see this, and nothing outside the module can. The tests drive the
     * REAL activity - real profile binding, real document-start registration, real asset
     * loader - because a rig that built its own WebView would be testing the rig.
     */
    @VisibleForTesting
    internal fun webViewForTest(): WebView? = webView

    /** The account this instance actually bound to, for instrumentation tests only. */
    @VisibleForTesting
    internal fun accountForTest(): Account = account

    // --- actions -------------------------------------------------------------------------

    private fun shellActions() = ShellActions(
        onGoToCode = {
            shellState = shellState?.copy(loadError = null)
            webView?.loadUrl(UrlPolicy.CODE_URL)
        },
        onSetMenuOpen = { open -> shellState = shellState?.copy(menuOpen = open) },
        onReload = {
            // recreate() rather than webView.reload(): a document-start script registration only
            // takes effect on a WebView built after it, so rebuilding is the only way a newly
            // downloaded userscript can apply without killing the app.
            persistLastUrl()
            recreate()
        },
        onSwitchAccount = ::switchTo,
        onSetAccountManagerOpen = { open ->
            // Closing the sheet drops any half-started removal with it: a confirmation left
            // pending behind a dismissed sheet would reappear from nowhere on the next open.
            shellState = shellState?.copy(
                accountManagerOpen = open,
                pendingRemoval = if (open) shellState?.pendingRemoval else null,
            )
        },
        onAddAccount = ::addAccount,
        onRequestRemoveAccount = { target -> shellState = shellState?.copy(pendingRemoval = target) },
        onConfirmRemoveAccount = ::removeAccount,
        onCheckForUpdate = { maybeCheckForUserscriptUpdate(force = true) },
        onRevertToBundled = {
            repository.revertToBundled()
            persistLastUrl()
            recreate()
        },
        onClearAccountData = ::clearAccountData,
        onDismissDialog = { shellState = shellState?.copy(dialog = null) },
        onDismissStatus = { shellState = shellState?.copy(status = null) },
        onRetryLoad = {
            shellState = shellState?.copy(loadError = null)
            webView?.reload()
        },
    )

    /**
     * Records who this account is signed in as, as reported by the page.
     *
     * The origin check is the second half of the bridge's fence (the first is
     * `AccountEmail.sanitize`, applied before this is ever called). The interface is exposed to
     * every page the WebView loads, including the bundled self-test fixtures and whatever a
     * mistyped link lands on, and only claude.ai can know the answer to this question - so
     * anything reported from elsewhere is dropped rather than allowed to relabel the menu.
     *
     * `UrlPolicy.claudePath` returns null for any URL that is not `https://claude.ai/...`, which
     * makes the check both the strict one and the JVM-testable one.
     */
    private fun recordAccountEmail(email: String) {
        val url = webView?.url
        if (UrlPolicy.claudePath(url) == null) {
            Log.i(TAG, "ignoring an account email reported from a non-claude.ai page")
            return
        }
        if (store.email(account) == email && shellState?.accountEmail == email) return
        store.setEmail(account, email)
        shellState = shellState?.copy(accountEmail = email, accounts = accountEntries())
        // The launcher shortcut carries the same name as the menu item, so learning the address
        // has to reach both. This is the only moment it can: on the launch that signs in, the
        // shortcuts were published before the page had answered.
        publishShortcuts()
    }

    /**
     * Opens [target], which is what a switch is: `WebViewCompat.setProfile` cannot re-point a
     * live WebView, so the activity is re-entered and rebuilt around the other profile.
     *
     * SINGLE_TOP rather than a new task, so this lands in [onNewIntent] on the one instance and
     * that instance decides whether to `recreate()` - the launchMode is singleTask, and starting
     * a second task would leave two Recents cards for one app.
     */
    private fun switchTo(target: Account) {
        if (target == account) return
        if (!capabilities.multipleAccountsAvailable) {
            shellState = shellState?.copy(dialog = MULTI_PROFILE_DIALOG)
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_ACCOUNT, target.id)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    /**
     * Adds an account and opens it straight away.
     *
     * Opening it is the point: an account is added in order to sign into it, and a new empty slot
     * that sat there until the user found the switch item would just be a second step. The new
     * account's WebView profile does not exist until this switch binds one.
     */
    private fun addAccount() {
        if (!capabilities.multipleAccountsAvailable) {
            shellState = shellState?.copy(dialog = MULTI_PROFILE_DIALOG)
            return
        }
        val added = store.addAccount()
        if (added == null) {
            shellState = shellState?.copy(dialog = ROSTER_FULL_DIALOG)
            return
        }
        roster = store.accounts
        shellState = shellState?.copy(accounts = accountEntries())
        publishShortcuts()
        switchTo(added)
    }

    /**
     * Removes [target] and deletes its WebView profile.
     *
     * The profile goes first and the roster entry only if that succeeded - see
     * [AccountStore.removeAccount] for why that order and not the other one. A refusal is
     * surfaced as a dialog rather than logged: the user just confirmed a destructive action, and
     * silence would read as "it worked".
     */
    private fun removeAccount(target: Account) {
        shellState = shellState?.copy(pendingRemoval = null)
        if (target == account) {
            // Not reachable from the sheet, which draws no remove control on the open account.
            // Guarded anyway: deleting the profile bound to the live WebView is exactly the
            // IllegalStateException ProfileStore documents, and this is the only caller.
            shellState = shellState?.copy(dialog = REMOVE_CURRENT_DIALOG)
            return
        }
        if (!AccountProfiles.delete(target, capabilities)) {
            shellState = shellState?.copy(dialog = REMOVE_FAILED_DIALOG)
            return
        }
        if (!store.removeAccount(target)) {
            shellState = shellState?.copy(dialog = REMOVE_FAILED_DIALOG)
            return
        }
        roster = store.accounts
        shellState = shellState?.copy(accounts = accountEntries())
        publishShortcuts()
    }

    /** Each account paired with what to call it: its address when known, its slot label if not. */
    private fun accountEntries(): List<AccountEntry> =
        roster.map { AccountEntry(it, store.email(it) ?: it.label) }

    private fun publishShortcuts() {
        AccountShortcuts.publish(this, roster) { store.email(it) ?: it.label }
    }

    private fun clearAccountData() {
        val view = webView
        runCatching {
            if (capabilities.multiProfile && view != null) {
                val profile = WebViewCompat.getProfile(view)
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
            } else {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
                android.webkit.WebStorage.getInstance().deleteAllData()
            }
        }.onFailure { Log.w(TAG, "clearing ${account.profileName} failed", it) }
        store.clearAccountPrefs(account)
        store.setLastUrl(account, null)
        recreate()
    }

    private fun maybeCheckForUserscriptUpdate(force: Boolean) {
        lifecycleScope.launch {
            val outcome = UserscriptUpdater(repository).check(force)
            val message = when (outcome) {
                is UserscriptUpdater.Outcome.Updated ->
                    "Userscript ${outcome.to} downloaded - reload to apply."
                UserscriptUpdater.Outcome.AlreadyCurrent -> if (force) "Userscript is up to date." else null
                UserscriptUpdater.Outcome.Skipped -> null
                is UserscriptUpdater.Outcome.Failed -> if (force) {
                    "Update check failed: ${outcome.reason}"
                } else {
                    Log.i(TAG, "background update check failed: ${outcome.reason}")
                    null
                }
            }
            if (message != null) shellState = shellState?.copy(status = message)
        }
    }

    private fun openExternally(uri: Uri) {
        val launched = runCatching {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, uri)
        }.isSuccess
        if (!launched) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { Log.w(TAG, "no handler for $uri", it) }
        }
    }

    private fun routePopup(uri: Uri) {
        when (UrlPolicy.decide(uri)) {
            UrlPolicy.Decision.InApp -> webView?.loadUrl(uri.toString())
            UrlPolicy.Decision.BlockedGoogleSignIn -> explainGoogleSignIn(uri)
            UrlPolicy.Decision.External -> openExternally(uri)
        }
    }

    private fun explainGoogleSignIn(uri: Uri) {
        Log.i(TAG, "blocked Google sign-in navigation: $uri")
        shellState = shellState?.copy(
            dialog = ShellDialog(
                title = "Google sign-in will not work here",
                message = "Google blocks its sign-in pages inside app WebViews, and it enforces " +
                    "that on its own servers - there is nothing this app can change.\n\n" +
                    "Use \"Continue with email\" instead. Claude emails a login code, which " +
                    "works normally in this app.",
            ),
        )
    }

    // --- plumbing ------------------------------------------------------------------------

    /**
     * Which account this launch is for.
     *
     * Order matters: an explicit request (a launcher shortcut, an account switch, an adb launch)
     * beats a restored instance state, which beats the last account used. A plain launcher tap
     * carries none of the first two and lands on the last account.
     *
     * Every candidate goes through [AccountRoster.resolve], so a request naming an account that
     * has since been removed opens the first account instead of binding a WebView to a profile
     * the app has no way to reach or clear. That is not hypothetical: a launcher shortcut pinned
     * before a removal keeps its extra forever.
     */
    private fun resolveAccount(intent: Intent?, savedInstanceState: Bundle?): Account {
        val requested = Account.fromId(intent?.getStringExtra(EXTRA_ACCOUNT))
            ?: ACTION_ACCOUNTS[intent?.action]
            ?: Account.fromId(savedInstanceState?.getString(KEY_ACCOUNT))
        return AccountRoster.resolve(roster, requested ?: store.lastAccount)
    }

    private fun persistLastUrl() {
        val current = webView?.url
        val stored = store.lastUrl(account)
        // Only a /code URL is a place this app can resume into, and anything else must leave the
        // last good one alone rather than overwrite or clear it - see ResumePoint.
        val next = ResumePoint.next(stored = stored, current = current)
        if (next != stored) store.setLastUrl(account, next)
    }

    private fun applyTaskDescription() {
        // One Recents entry per account. Without this they are all "K4y Code" with the same icon
        // and picking the right one is a guess. The address when the account has reported one,
        // for the same reason the menu shows it: the slot letter is not what the account is.
        runCatching {
            @Suppress("DEPRECATION")
            setTaskDescription(
                ActivityManager.TaskDescription(store.email(account) ?: account.label, null, account.accentColor),
            )
        }
    }

    private fun buildBanner(profileFallback: Boolean): String? = when {
        profileFallback && !capabilities.multiProfile ->
            "This WebView has no multi-profile support, so every account would share one " +
                "session. Only ${AccountRoster.first(roster).label} is available."
        profileFallback ->
            "Could not open this account's own session store - running on the shared default " +
                "profile. Do not sign in to a second account."
        !capabilities.documentStartScript ->
            "This WebView cannot run scripts at document-start. The userscript is injected late, " +
                "so gestures, the keyboard guard and swipe navigation may misbehave."
        else -> null
    }

    private fun readAsset(name: String): String =
        assets.open(name).bufferedReader().use { it.readText() }

    /**
     * An ARGB colour int as the CSS hex the injected button strokes its glyph with.
     *
     * Alpha is dropped rather than emitted as `#AARRGGBB`, which CSS does not accept in that
     * order - the account accents are fully opaque, so there is nothing to lose.
     */
    private fun cssColor(argb: Int): String =
        String.format(java.util.Locale.ROOT, "#%06X", 0xFFFFFF and argb)

    /**
     * The extra's value, or null when it was not supplied.
     *
     * `getBooleanExtra` forces a default at the call site and then makes "absent" and "explicitly
     * false" indistinguishable, which is precisely the distinction a per-launch override needs to
     * keep: absent has to mean "leave the shipped default alone".
     */
    private fun Intent.booleanExtraOrNull(name: String): Boolean? =
        if (hasExtra(name)) getBooleanExtra(name, false) else null

    private companion object {
        const val TAG = "K4yCode"

        const val EXTRA_ACCOUNT = "account"
        const val EXTRA_SELFTEST = "ccm_selftest"
        const val KEY_ACCOUNT = "k4y_account"

        const val BUNDLED_ASSET = "claude-code-mobile.user.js"
        const val PRELUDE_ASSET = "ccm-gm-shim.js"
        const val MARKER_ASSET = "ccm-marker.js"
        const val ACCOUNT_EMAIL_ASSET = "ccm-account-email.js"
        const val MENU_BUTTON_ASSET = "ccm-menu-button.js"

        const val SELFTEST_NODOCK = "nodock"

        const val SELFTEST_URL =
            "https://appassets.androidplatform.net/code/selftest/code.html"

        /** The dock-free fixture: no control row, so the injected button stands down and the
         * native pill takes over. Both fixtures live under /code/ because that prefix is what
         * makes the wrapped userscript's path guard let the pipeline run at all. */
        const val SELFTEST_NODOCK_URL =
            "https://appassets.androidplatform.net/code/selftest/nodock.html"

        /**
         * BACK-COMPAT ONLY. The two static launcher shortcuts this app shipped with carried an
         * ACTION rather than an extra, because `shortcuts.xml`'s `<intent>` element has no
         * documented support for extras. Those static shortcuts are gone - the roster is dynamic
         * now and so are the shortcuts, which are real Intents and carry the account as a plain
         * extra (see [AccountShortcuts]).
         *
         * These two actions stay resolvable because a shortcut PINNED to a home screen under the
         * old build keeps firing its original intent forever, and the alternative is a pinned
         * shortcut that silently opens the wrong account.
         */
        val ACTION_ACCOUNTS: Map<String?, Account> = mapOf(
            "com.k4y.code.action.OPEN_ACCOUNT_A" to Account.A,
            "com.k4y.code.action.OPEN_ACCOUNT_B" to Account.B,
        )

        val MULTI_PROFILE_DIALOG = ShellDialog(
            title = "Multiple accounts unavailable",
            message = "The system WebView on this device does not support multiple profiles, " +
                "so accounts cannot have separate cookie jars.\n\n" +
                "Sharing one jar between two subscriptions would silently sign one of them " +
                "out, so only the first account is available rather than run in that state. " +
                "Updating Android System WebView from Play usually fixes this.\n\n" +
                "Nothing has been deleted - the other accounts' sessions are still on disk and " +
                "come back when the WebView supports profiles again.",
        )

        val ROSTER_FULL_DIALOG = ShellDialog(
            title = "No room for another account",
            message = "K4y Code holds ${AccountRoster.MAX_ACCOUNTS} accounts, which is one per " +
                "accent colour - and the colour is the only always-visible cue for which " +
                "account is on screen.\n\nRemove one to add another.",
        )

        val REMOVE_CURRENT_DIALOG = ShellDialog(
            title = "Switch away first",
            message = "This account is the one currently open, and its session store is in use " +
                "by the running WebView.\n\nSwitch to another account, then remove it.",
        )

        val REMOVE_FAILED_DIALOG = ShellDialog(
            title = "Could not remove the account",
            message = "The system WebView refused to delete this account's session store, so " +
                "the account has been left exactly as it was rather than listed as removed " +
                "while its session is still signed in.\n\nThe log has the reason.",
        )
    }
}
