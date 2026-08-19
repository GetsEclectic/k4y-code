package com.k4y.code.ui

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.k4y.code.account.Account
import com.k4y.code.account.AccountRoster

/**
 * The FALLBACK menu handle: a pill floating over the right edge of the page.
 *
 * The primary entry point is no longer here. It is a button injected into claude.ai/code's own
 * bottom control row, between the permission-mode toggle and the model selector
 * (`assets/ccm-menu-button.js`), because a floating pill has to sit on top of SOMETHING and what
 * it sat on top of was the conversation (Ben, 2026-08-17: "looks kind of ugly covering session
 * text"). A button that lives in the page's own control row covers nothing.
 *
 * This handle stays for every state where that row does not exist - the login page, the session
 * list, a claude.ai restructure that breaks the DOM hook - and only then. Two earlier placements
 * left the app with no reachable entry point at all, so the fallback is not optional.
 *
 * [TARGET_WIDTH] x [TARGET_HEIGHT] of hit area with a much smaller visible pill inside it:
 * Material's minimum applies to the touchable region, not to the ink.
 */
private val TARGET_WIDTH = 32.dp
private val TARGET_HEIGHT = 56.dp
private val PILL_WIDTH = 5.dp
private val PILL_HEIGHT = 34.dp

/** The accent dot that identifies an account in the manage-accounts sheet. */
private val SWATCH_SIZE = 12.dp

/**
 * Where the handle sits vertically, as a Compose alignment bias (-1 top, 0 centre, +1 bottom).
 *
 * Above centre on purpose: below it lands in the composer and its send button, and at the very
 * top it is back in the system's gesture region.
 */
private const val HANDLE_VERTICAL_BIAS = -0.35f

/** Resting opacity. Visible enough to find, faint enough not to read as part of the page. */
private const val HANDLE_ALPHA = 0.5f

/**
 * Accessibility label on the handle, and the string `scripts/ccm_viewport_probe.py --menu-check`
 * looks for in a `uiautomator dump` to locate and tap it. Changing it breaks that gate.
 *
 * The injected page button carries the SAME label: one control, one name, however it is reached.
 * That is also why the probe still works either way - whichever of the two is present is the one
 * it finds, and they are mutually exclusive by construction.
 */
const val HANDLE_DESCRIPTION = "K4y Code menu"

/**
 * One account as the UI needs it: the account itself and what to call it.
 *
 * The name is resolved by the activity, not here, because only it can read storage - and the
 * name of an account that is not loaded can only come from storage, its WebView profile not
 * being running. See `AccountStore.email`.
 */
data class AccountEntry(val account: Account, val name: String)

/** Everything the shell needs to render. Immutable; the activity rebuilds it on change. */
data class ShellState(
    val account: Account,
    /**
     * The claude.ai address the loaded account is signed in as, or null when no page has reported
     * one yet (a fresh install, a signed-out profile, or a claude.ai change that broke the
     * resolver). Every use falls back to [Account.label], so null is a wording difference and
     * never a missing control.
     */
    val accountEmail: String?,
    /**
     * Every account on the roster, in roster order, including the loaded one. Names for the other
     * accounts come from storage rather than from a page, which is exactly why the address is
     * persisted per account.
     */
    val accounts: List<AccountEntry>,
    val userscriptVersion: String,
    val userscriptSource: String,
    /**
     * False when the system WebView cannot give each account its own cookie jar. The roster is
     * collapsed to one account in that state, so there is nothing to switch to and nothing safe
     * to add.
     */
    val multipleAccountsAvailable: Boolean,
    /**
     * True while the page itself carries the menu button, which is when the floating fallback
     * handle must NOT be drawn. Reported by the injected script through [com.k4y.code.web.MenuBridge]
     * and reset pessimistically on every navigation.
     */
    val webMenuMounted: Boolean,
    /**
     * Whether the menu is open. Hoisted out of the handle because the page button opens the same
     * menu through the bridge, and a `remember` inside a composable that may not even be composed
     * cannot be opened from outside it.
     */
    val menuOpen: Boolean,
    /** Whether the manage-accounts sheet is up. */
    val accountManagerOpen: Boolean,
    /**
     * The account a removal is waiting for confirmation on, or null.
     *
     * Removal is the only action in this app that destroys a login on purpose, and a login here
     * costs a sign-in on a phone with no password manager involved. It gets its own confirmation
     * step for the same reason the app's own documentation shouts about never clearing app data.
     */
    val pendingRemoval: Account?,
    /** Non-null while something is degraded and the user deserves to know. */
    val banner: String?,
    /** Non-null while the last main-frame load failed. */
    val loadError: String?,
    /** Non-null while a modal needs acknowledging. */
    val dialog: ShellDialog?,
    /** Transient one-line status, e.g. the result of an update check. */
    val status: String?,
) {
    /**
     * What to call the loaded account in the menu: its address when the page has told us one,
     * and the profile-slot label otherwise.
     *
     * "K4y Code · A" names a WebView profile directory, which is an implementation detail Ben has
     * to translate every time he reads it (2026-08-19: the switch should show "the email address
     * that account is associated with, not 'a' or 'b'"). The address is the thing an account
     * actually is.
     */
    val accountName: String get() = accountEmail ?: account.label

    /**
     * The accounts a switch item can move to, in roster order.
     *
     * Empty when there is only one account, or when the WebView cannot isolate profiles at all.
     */
    val otherAccounts: List<AccountEntry>
        get() = if (multipleAccountsAvailable) accounts.filter { it.account != account } else emptyList()

    /** Whether another account can be added: the palette is the cap, see [AccountRoster]. */
    val canAddAccount: Boolean
        get() = multipleAccountsAvailable && accounts.size < AccountRoster.MAX_ACCOUNTS

    /** The name shown for [account], or its slot label when it is not on the roster. */
    fun nameOf(account: Account): String =
        accounts.firstOrNull { it.account == account }?.name ?: account.label
}

data class ShellDialog(val title: String, val message: String)

/** Everything the shell can ask the activity to do. */
data class ShellActions(
    /**
     * The universal recovery path. Every heuristic that keeps the WebView pointed at /code can
     * miss - a claude.ai redirect nobody has seen yet, a landing page not on the allowlist - and
     * when one does, the app is a chrome-less browser with no address bar. This is the way out.
     */
    val onGoToCode: () -> Unit,
    val onSetMenuOpen: (Boolean) -> Unit,
    val onReload: () -> Unit,
    /** Switch to a specific account. One tap per account, straight from the menu. */
    val onSwitchAccount: (Account) -> Unit,
    val onSetAccountManagerOpen: (Boolean) -> Unit,
    val onAddAccount: () -> Unit,
    /** Stage one of a removal: raise the confirmation. Null cancels it. */
    val onRequestRemoveAccount: (Account?) -> Unit,
    /** Stage two: actually remove the account and delete its WebView profile. */
    val onConfirmRemoveAccount: (Account) -> Unit,
    val onCheckForUpdate: () -> Unit,
    val onRevertToBundled: () -> Unit,
    val onClearAccountData: () -> Unit,
    val onDismissDialog: () -> Unit,
    val onDismissStatus: () -> Unit,
    val onRetryLoad: () -> Unit,
)

/**
 * The whole UI.
 *
 * There is no top bar, no FAB and no pull-to-refresh. A browser chrome would cost the vertical
 * space this app exists to reclaim, and pull-to-refresh in particular is actively wrong here:
 * `SwipeRefresh`'s `canChildScrollUp` heuristic reads `webView.scrollY`, which stays pinned at
 * 0 for claude.ai/code because the transcript scrolls in an inner element - so the refresh
 * gesture would fire every time the user scrolled up through their own conversation.
 *
 * The control surface is a button injected into the page's own bottom control row, with the
 * floating [MenuHandle] as the fallback for pages that have no such row. Three earlier placements
 * failed and all three failures are encoded here: painted into the status-bar inset it was
 * unreachable (the system takes gestures up there), as a 28dp band inside the layout it worked but
 * taxed every screen, and as a floating pill it cost nothing but covered the conversation.
 *
 * The account accent still reaches the top of the display, but only as paint behind the status
 * bar, which is height the system bar had already taken.
 */
@Composable
fun CcmShell(
    state: ShellState,
    actions: ShellActions,
    webViewProvider: () -> WebView,
) {
    val accent = Color(state.account.accentColor)

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Paint only, and the only place the account colour still shows at full strength. Costs
        // nothing: this is the height the status bar had already taken. Deliberately NOT
        // touchable - the system takes gestures in this region, which is why no control lives here.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .background(accent),
        )

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            state.banner?.let { BannerRow(it) }
            state.status?.let { StatusRow(it, actions.onDismissStatus) }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // The WebView is inside safeDrawingPadding, and safeDrawing includes the IME.
                // That is what makes the composer ride above the soft keyboard without any
                // resize plumbing: the WebView's own bounds shrink, and Chromium reflows the
                // page the way interactive-widget=resizes-content says it should.
                AndroidView(
                    factory = { webViewProvider() },
                    modifier = Modifier.fillMaxSize(),
                )
                state.loadError?.let { LoadErrorCard(it, actions.onRetryLoad) }
            }
        }

        // The menu layer is a SIBLING of the Column, not a row in it - that is what makes it
        // free. An overlay with no pointer-input modifier of its own is not a hit target, so page
        // touches outside the handle's own bounds still reach the WebView underneath.
        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                // Keep it inboard of the back-gesture strip the system reserves along the
                // display edges. Sitting flush against the edge would make every attempt to
                // open the menu a coin flip against a system back swipe - the same class of
                // mistake as the original status-bar placement.
                .windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal)),
        ) {
            if (state.webMenuMounted) {
                // The page carries the button, so there is nothing to draw - only somewhere for
                // the dropdown to hang from. Anchored at the bottom centre, next to the control
                // row the button lives in, so the menu opens upward out of the same place the
                // user tapped. A 1dp box has no ink and no hit area of its own.
                Box(Modifier.align(BiasAlignment(horizontalBias = 0f, verticalBias = 1f)).size(1.dp)) {
                    CcmMenu(state, actions)
                }
            } else {
                MenuHandle(
                    accent = accent,
                    onOpen = { actions.onSetMenuOpen(true) },
                    modifier = Modifier.align(
                        BiasAlignment(horizontalBias = 1f, verticalBias = HANDLE_VERTICAL_BIAS),
                    ),
                ) {
                    CcmMenu(state, actions)
                }
            }
        }

        if (state.accountManagerOpen) AccountManagerDialog(state, actions)
        state.pendingRemoval?.let { RemoveAccountDialog(state, it, actions) }

        state.dialog?.let { dialog ->
            AlertDialog(
                onDismissRequest = actions.onDismissDialog,
                confirmButton = {
                    TextButton(onClick = actions.onDismissDialog) { Text("OK") }
                },
                title = { Text(dialog.title) },
                text = { Text(dialog.message) },
            )
        }
    }
}

@Composable
private fun MenuHandle(
    accent: Color,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    menu: @Composable () -> Unit,
) {
    // The hit area. Its size is the whole reason this is a Box and not just the pill: the pill is
    // 5dp wide, which is untappable, while the target around it clears Material's minimum.
    Box(
        modifier
            .size(width = TARGET_WIDTH, height = TARGET_HEIGHT)
            // A 5dp pill with no label is invisible to TalkBack and to uiautomator alike. The
            // description is what lets an automated gate find this control, tap it, and prove the
            // app's ONLY entry point still works - so it is a test hook and an accessibility fix
            // in the same line.
            .semantics {
                contentDescription = HANDLE_DESCRIPTION
                role = Role.Button
            }
            .pointerInput(Unit) {
                // A plain TAP opens the menu, not just a long-press. Long-press-only made this
                // undiscoverable: long-pressing the page body instead hits Chromium's own text
                // selection, which feels identical - haptic, no menu - so the gesture reads as
                // broken rather than as aimed at the wrong target.
                detectTapGestures(onTap = { onOpen() }, onLongPress = { onOpen() })
            },
        contentAlignment = Alignment.Center,
    ) {
        // The visible pill. Accent-coloured rather than white, so it doubles as the
        // which-account indicator now that there is no band to carry that signal.
        Box(
            Modifier
                .size(width = PILL_WIDTH, height = PILL_HEIGHT)
                .background(accent.copy(alpha = HANDLE_ALPHA), RoundedCornerShape(PILL_WIDTH)),
        )
        menu()
    }
}

/**
 * The menu itself, anchored wherever it is composed.
 *
 * One definition, two anchors: the floating handle when the page has no control row to mount the
 * button into, and an invisible bottom-centre box when it does. Only ever one of the two is
 * composed, so there is only ever one dropdown.
 *
 * **The order is bottom-weighted on purpose.** The primary anchor sits at the bottom of the screen
 * and the dropdown opens upward out of it, so the LAST item here is the one nearest the finger that
 * just tapped the button. The account switches are the most-tapped entries and are therefore last
 * (Ben, 2026-08-18: "move the switch item to the bottom so my finger doesn't have to move far from
 * the hamburger"), with the two other everyday actions just above them. That is also why the
 * destructive items sit at the very top: they are the ones that must NOT be where the thumb lands.
 *
 * **Every account gets its own row rather than a picker.** A roster of n accounts behind a
 * "Switch account" submenu would cost two taps for every switch, including the two-account case
 * that costs one today. Rows are one tap regardless of n, and n is small by construction
 * ([AccountRoster.MAX_ACCOUNTS]); adding and removing accounts is rare enough to live behind the
 * manage sheet instead.
 *
 * The six per-module userscript toggles that used to sit between the groups are gone (Ben,
 * 2026-08-18: "they take up a lot of space and I don't use them"). Six checkbox rows were over
 * half the menu's height; the modules are now always on, which is what every one of them
 * defaulted to.
 */
@Composable
private fun CcmMenu(state: ShellState, actions: ShellActions) {
    val close = { actions.onSetMenuOpen(false) }
    Box {
        DropdownMenu(expanded = state.menuOpen, onDismissRequest = close) {
            DropdownMenuItem(
                text = { Text("Manage accounts") },
                onClick = { close(); actions.onSetAccountManagerOpen(true) },
            )
            DropdownMenuItem(
                text = { Text("Clear ${state.accountName} data") },
                onClick = { close(); actions.onClearAccountData() },
            )

            HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Text(
                        "Userscript ${state.userscriptVersion} (${state.userscriptSource})",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                enabled = false,
                onClick = {},
            )
            DropdownMenuItem(
                text = { Text("Check for update now") },
                onClick = { close(); actions.onCheckForUpdate() },
            )
            DropdownMenuItem(
                text = { Text("Revert to bundled userscript") },
                onClick = { close(); actions.onRevertToBundled() },
            )

            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Go to Code") },
                onClick = { close(); actions.onGoToCode() },
            )
            DropdownMenuItem(
                text = { Text("Reload") },
                onClick = { close(); actions.onReload() },
            )
            if (!state.multipleAccountsAvailable) {
                // Kept as a visible, disabled row rather than dropped: an entry point that
                // silently vanishes reads as a broken build, and tapping it is how the user
                // reaches the dialog explaining why the WebView cannot do this.
                DropdownMenuItem(
                    text = { Text("Switch account (unavailable)") },
                    enabled = false,
                    onClick = {},
                )
            }
            state.otherAccounts.forEach { entry ->
                DropdownMenuItem(
                    text = { Text("Switch to ${entry.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { close(); actions.onSwitchAccount(entry.account) },
                )
            }
        }
    }
}

/**
 * Add and remove accounts.
 *
 * A sheet rather than more menu rows: adding is a once-a-year action and removing destroys a
 * login, so neither belongs in the surface Ben taps a dozen times a day. Switching stays in the
 * menu precisely because it does not belong here.
 *
 * The current account carries no remove control at all. Removing it would mean tearing down the
 * WebView that is running, on the profile that is bound to it - `ProfileStore.deleteProfile`
 * refuses a profile in use - so the affordance would be a button that cannot work. Switch away
 * first; the sheet says so.
 */
@Composable
private fun AccountManagerDialog(state: ShellState, actions: ShellActions) {
    val close = { actions.onSetAccountManagerOpen(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Accounts") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.accounts.forEach { entry ->
                    AccountRow(
                        entry = entry,
                        isCurrent = entry.account == state.account,
                        canRemove = state.accounts.size > 1,
                        onRemove = { actions.onRequestRemoveAccount(entry.account) },
                    )
                }
                Text(
                    text = if (state.accounts.size > 1) {
                        "Removing an account deletes its session. Switch to an account first to " +
                            "remove another one."
                    } else {
                        "Removing an account deletes its session."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = state.canAddAccount,
                onClick = { close(); actions.onAddAccount() },
            ) {
                Text(if (state.canAddAccount) "Add account" else "Add account (unavailable)")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

@Composable
private fun AccountRow(
    entry: AccountEntry,
    isCurrent: Boolean,
    canRemove: Boolean,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        // The same accent this account paints its status strip and its launcher shortcut with.
        // It is what makes a row identifiable before it has ever been signed in and has nothing
        // but a slot label to show.
        Box(
            Modifier
                .size(SWATCH_SIZE)
                .background(Color(entry.account.accentColor), CircleShape),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (isCurrent) {
                Text(
                    "Open now",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!isCurrent && canRemove) {
            TextButton(onClick = onRemove) { Text("Remove") }
        } else {
            // Reserve the width so the names line up whether or not a row has a button. A ragged
            // left edge on the only list in the app reads as a rendering bug.
            Box(Modifier.width(REMOVE_BUTTON_WIDTH))
        }
    }
}

private val REMOVE_BUTTON_WIDTH = 88.dp

@Composable
private fun RemoveAccountDialog(state: ShellState, account: Account, actions: ShellActions) {
    val cancel = { actions.onRequestRemoveAccount(null) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Remove ${state.nameOf(account)}?") },
        text = {
            Text(
                "This deletes the account's cookies and site data, which signs it out of " +
                    "claude.ai in this app. There is no backup - signing back in means doing it " +
                    "by hand on the phone.\n\nThe other accounts are untouched.",
            )
        },
        confirmButton = {
            TextButton(onClick = { actions.onConfirmRemoveAccount(account) }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}

@Composable
private fun BannerRow(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun StatusRow(message: String, onDismiss: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LoadErrorCard(message: String, onRetry: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Could not load claude.ai", style = MaterialTheme.typography.titleMedium)
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}
