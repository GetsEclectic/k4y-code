# K4y Code

An Android app that wraps `claude.ai/code` in a full-screen WebView, so Claude Code on a phone
behaves like an app instead of a tab.

It is not an API client and it does not reimplement anything. It loads the same web client you
already use, and fixes the three things that make that web client annoying on a phone.

**[Download the latest APK](../../releases/latest)** - Android 8.0+, no Play Store, 8.3 MB.

---

## What it actually does

**1. Gives you back the browser chrome.** No URL bar, no tab strip, no bottom toolbar. On a
Pixel that is roughly 15% of the screen handed back to the transcript. The app draws one thin
colored strip and nothing else.

**2. Runs the `claude-code-mobile` userscript, always.** The
[claude-code-mobile](https://github.com/GetsEclectic/claude-code-mobile-userscript) userscript
fixes a pile of mobile rough edges in the web client. Normally you need Violentmonkey or
Tampermonkey installed, enabled, and not broken by the last browser update. Here the script is
bundled in the APK and injected at document-start on every navigation, so there is no extension
to manage and no "did it run this time" question. The app also updates the script on its own
(see below).

**3. Keeps several accounts signed in at once.** Each account gets its own
`androidx.webkit` WebView profile, which means its own cookie jar. Two or twelve claude.ai
logins stay live simultaneously and are one tap apart, which a single browser cannot do without
incognito windows or a second browser. Each account gets its own accent color, shown on the
status strip, the Recents card and the launcher icon, so you always know which one you are
looking at.

## Install

Grab the APK from the [releases page](../../releases/latest) and install it. Android will ask
you to allow installs from your browser or file manager the first time.

If you use [Obtainium](https://github.com/ImranR98/Obtainium), point it at this repo's URL and
it will track releases and update the app for you.

**Updating: always install over the top.** Never uninstall first. See the next section for why
that matters more here than in most apps.

## Read this before you sign in

**Your logins are the app's data, and there is no backup.** Each account's claude.ai session
lives in a WebView profile inside the app's private storage. `android:allowBackup="false"` is
set deliberately - live session cookies are not something that belongs in a cloud backup or a
device-to-device transfer.

So three things will sign you out of every account at once, with no way back except logging in
again by hand:

- Uninstalling the app.
- "Clear storage" in Android's app settings.
- Installing a build signed with a different key, because Android refuses that as an update and
  the only way through is an uninstall.

The last one is the one that catches people. Releases published here are all signed with the
same key, so updating between them is always safe. But an APK **you** build from this source is
signed with your own debug key, so it will not install over a release from this page, and vice
versa. Pick one or the other and stay on it.

The in-app menu has a per-account "Clear data" item, which is the deliberate version of this and
only touches the one account you are looking at.

## Using it

The whole UI is the page. Everything else is behind one menu, which you open either from the
hamburger the app injects into claude.ai's own bottom control row, or - on pages that have no
control row, like the login screen - from a small handle the app draws itself. You get exactly
one of those two at any time.

The menu, in the order it appears:

| Item | What it does |
|---|---|
| Manage accounts | Add or remove accounts, up to 12. Removal takes a second confirmation. |
| Clear \<account\> data | Cookies and storage for the account on screen. Signs that one account out. |
| Userscript version | The version currently live, as a label. |
| Check for update now | Forces an update check instead of waiting for the 6-hour timer. |
| Revert to bundled userscript | One-tap rollback to the copy shipped in the APK. |
| Go to Code | Back to `claude.ai/code` from wherever you have wandered. |
| Reload | Rebuilds the WebView. Also how a freshly downloaded userscript takes effect. |
| Switch to \<account\> | One row per other account. |

The menu opens upward from the bottom of the screen, so the items nearest your thumb are the
ones you use most (account switching), and the destructive ones sit farthest away.

Long-pressing the launcher icon gives you shortcuts straight into specific accounts.

## Known limitations

These are properties of wrapping a website, not bugs with fixes pending.

- **No push notifications.** A WebView has no Web Push, and claude.ai has no Android push
  integration to hook into. Nothing short of a real native client changes this.
- **Google sign-in does not work.** Google blocks its sign-in pages inside app WebViews and
  enforces it server-side. Use "Continue with email" - Claude mails you a login code and that
  works normally. The app detects the attempt and explains rather than showing you a dead page.
- **Switching accounts restarts the activity.** `WebViewCompat.setProfile()` only works on a
  WebView that has never navigated, so there is no way to re-point a live WebView at a different
  cookie jar. Switching necessarily builds a new one.
- **It is a WebView, not Firefox.** The userscript is tuned against Firefox on a Pixel. A
  Chromium WebView renders some things differently, so a module that behaves on the phone
  browser can misbehave here. That is what "revert to bundled" is for.

## What it sends where

The app has no analytics, no crash reporting, no ad SDK and no Firebase SDK. There are exactly
two network destinations in the whole codebase:

1. `https://claude.ai` - the WebView, doing what you asked it to.
2. `https://raw.githubusercontent.com/GetsEclectic/claude-code-mobile-userscript/main/claude-code-mobile.user.js`
   - a conditional GET, at most once every 6 hours, to see if the userscript has a new version.

`usesCleartextTraffic="false"` is set, so the app cannot make a plaintext HTTP request at all.

The permissions in the manifest are `INTERNET`, `ACCESS_NETWORK_STATE`, and `RECORD_AUDIO` +
`CAMERA`. The last two exist only because a `WebChromeClient` cannot grant the page a permission
the app does not itself hold, and dictation and image attachments are first-class on
claude.ai/code. Both are requested at the moment you use them, never at startup, and denying
them costs you those two page features and nothing else.

## The userscript, and how it stays current

The APK ships a copy of the userscript, which is the floor a fresh install starts from. At
runtime the app checks the public repo at most every 6 hours, validates what comes back (header
present, `@match` correct, `@version` parseable, size sane), and swaps it in atomically. A
downloaded script is only ever accepted if its version is strictly newer, so an upstream
rollback cannot drag your install backwards.

"Revert to bundled" is the only rollback, and it is enough: a bad userscript breaks a page, not
the app.

To move the bundled copy in a checkout:

```
./tools/sync-bundled-userscript.sh          # fetch, validate, write, print the version
./tools/sync-bundled-userscript.sh --check  # report drift, change nothing
```

Then run the unit tests. They validate the real bundled asset, so a reshaped upstream script
fails there rather than on your phone.

## How the injection works

Five scripts are registered with `WebViewCompat.addDocumentStartJavaScript` before the WebView
ever navigates, and they run in registration order:

1. **`ccm-gm-shim.js`** seeds the module flags into localStorage and defines `GM_addStyle`. It
   deliberately does not define `GM_xmlhttpRequest`: the userscript's telemetry module is gated
   on that identifier being absent, so a no-op stub would be strictly worse than nothing.
2. **The userscript**, byte for byte, wrapped in a path guard. `allowedOriginRules` is
   origin-granular and cannot express the script's own `https://claude.ai/code*` match, so the
   guard restores it. Without it the script would also run on the chat app, settings and login.
3. **`ccm-marker.js`** logs one line saying whether the userscript ran, whether its stylesheet
   applied, which version is live, and what the flags were.
4. **`ccm-account-email.js`** works out which account this profile is signed in as, so the menu
   can label it. It only ever reads an address out of a JSON value whose key is named something
   like "email", and never scans page text - an address quoted in a conversation must not become
   your account label.
5. **`ccm-menu-button.js`** mounts the hamburger into claude.ai's control row, anchored on the
   model selector rather than on any user-visible wording, so a copy change upstream cannot
   silently unmount it.

Watch all of it work:

```
adb logcat -s K4yCode:V
```

## Building it yourself

Standard Android project, no setup beyond an SDK:

```
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # the unit suite
./gradlew lintRelease
```

Requires JDK 17 and the Android SDK with API 36 (`compileSdk`/`targetSdk` 36, `minSdk` 26).

There is no keystore in this repo, on purpose - a committed private key with a published
password lets anyone build something that installs over this app on your device. With no
keystore present the build falls back to AGP's auto-generated debug key, which is why a fresh
clone builds and runs with no configuration at all. To sign with your own key:

```
./gradlew assembleRelease \
  -Pk4yCodeKeystore=/path/to/keystore.jks \
  -Pk4yCodeKeystorePassword=... \
  -Pk4yCodeKeyAlias=... \
  -Pk4yCodeKeyPassword=...
```

### Tests

The unit suite runs on the JVM and is where most of the real invariants live - the userscript
validator, the account roster and id rules, the email-shape rule shared between Kotlin and JS,
and the menu hook checked against six different page shapes.

Two of the tools directory scripts run the real assets in headless Chromium in seconds, which is
a much better first instrument than an emulator:

```
node tools/menu-hook-probe.js
node tools/account-email-probe.js
```

There is also a network-free, login-free self-test that drives the whole injection pipeline
against a bundled fixture page:

```
adb shell am start -n com.k4y.code/.MainActivity --es ccm_selftest 1
```

The instrumentation suite in `app/src/androidTest` drives that same fixture and is the only
place profile isolation, the `GM_addStyle` CSP fallback and document-start ordering are actually
proven.

## Layout

```
app/src/main/kotlin/com/k4y/code/
  MainActivity.kt          one activity, one WebView, one account at a time
  account/                 the roster, ids, colors, shortcuts, and what is persisted
  script/                  userscript storage, validation, versioning, updates
  ui/                      the Compose shell (a strip, a menu, a banner, an error card)
  web/                     WebView construction, URL policy, downloads, chrome client
app/src/main/assets/
  claude-code-mobile.user.js   the bundled userscript, byte for byte from upstream
  ccm-*.js                     the injected prelude, marker, account resolver, menu hook
  selftest/                    network-free fixtures
tools/                     headless-Chromium probes and the userscript sync script
```

## Contributing

Development happens in a private monorepo and this repo is the published export, so a pull
request here cannot be merged directly. That is not a brush-off: open an issue or a PR, and a
patch that makes sense gets carried across with attribution.

Bug reports are most useful with a logcat slice (`adb logcat -s K4yCode:V`), which is designed
to say plainly what the injection pipeline did.

## License

MIT. See [LICENSE](LICENSE).

The bundled `claude-code-mobile.user.js` comes from
[GetsEclectic/claude-code-mobile-userscript](https://github.com/GetsEclectic/claude-code-mobile-userscript),
also MIT, copyright (c) 2026 Ben Solwitz.

Dependencies are AndroidX and Jetpack Compose (`androidx.webkit`, `androidx.browser`,
`androidx.core`, `androidx.activity`, `androidx.lifecycle`, Compose UI and Material 3), all
Apache-2.0, plus JUnit and AndroidX Test at test scope only.

## Not affiliated with Anthropic

This is an unofficial, community-built wrapper. It is not made, endorsed, or supported by
Anthropic. "Claude" and "Anthropic" are trademarks of Anthropic PBC, used here only to say what
this app wraps. You need your own claude.ai account, and your use of claude.ai through this app
is governed by Anthropic's terms, not by this project.
