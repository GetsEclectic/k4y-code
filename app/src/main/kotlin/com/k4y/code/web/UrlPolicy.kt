package com.k4y.code.web

import android.net.Uri

/**
 * Where a navigation is allowed to go.
 *
 * Pure so the rules can be read in one place and reasoned about without a WebView. The three
 * outcomes are exhaustive by construction, so a URL can never fall through to "load it and hope".
 */
object UrlPolicy {

    sealed interface Decision {
        /** Stays inside the app's WebView. */
        data object InApp : Decision

        /**
          * A Google sign-in / OAuth endpoint. Google blocks these inside app WebViews server
          * side, and every documented "workaround" is user-agent spoofing that Google detects
          * and that would put the account at risk. So the app explains the situation and points
          * at "Continue with email", which sends a login code and works fine here.
          */
        data object BlockedGoogleSignIn : Decision

        /** Anything else: hand it to a Custom Tab, which is a real browser with real controls. */
        data object External : Decision
    }

    /** The origin the userscript, cookies and document-start scripts are all scoped to. */
    const val CLAUDE_HOST: String = "claude.ai"

    /** The origin the instrumentation fixtures and the in-app self-test are served from. */
    const val ASSET_HOST: String = "appassets.androidplatform.net"

    /** The one page this app exists to show. */
    const val CODE_URL: String = "https://$CLAUDE_HOST/code"

    /**
     * The `/code` rule, in the JS form the document-start path guard needs.
     *
     * This is the SINGLE source of truth for "is this a page the userscript runs on".
     * [ScriptAssembler.PATH_GUARD][com.k4y.code.script.ScriptAssembler.PATH_GUARD] embeds this
     * literal, and [CODE_PATH] below is the Kotlin-side twin the app itself tests against.
     * Because this is a `const`, the compiler inlines it into ScriptAssembler - so ScriptAssembler
     * genuinely consumes this value while keeping its no-Android-types, no-runtime-dependency
     * property intact.
     *
     * The `(\/|$|\?|#)` tail is the boundary that stops `/codex` from matching. `\?` and `#` can
     * never fire against a real `location.pathname` (which excludes both) and are kept because
     * the same rule is applied to path-plus-query strings on the Kotlin side.
     *
     * Emitted JS: `/^\/code(\/|$|\?|#)/`
     */
    const val CODE_PATH_REGEX_JS: String = "/^\\/code(\\/|\$|\\?|#)/"

    /** [CODE_PATH_REGEX_JS] as a Kotlin regex. `UrlPolicyPathTest` pins the two together. */
    val CODE_PATH: Regex = Regex("""^/code(/|$|\?|#)""")

    /**
     * Does this path string name a page the userscript runs on?
     *
     * Takes a String rather than a `Uri` on purpose: `android.net.Uri` is an unimplemented stub
     * in JVM unit tests, and the rule this function encodes is exactly the rule that must be
     * fenced by a fast test rather than an emulator run.
     */
    fun isCodePath(path: String?): Boolean = path != null && CODE_PATH.containsMatchIn(path)

    /** Does this absolute URL point at a page the userscript runs on? */
    fun isCodeUrl(url: String?): Boolean = isCodePath(claudePath(url))

    /**
     * The bare path of an `https://claude.ai/...` URL, query and fragment stripped, or null when
     * the URL is not on claude.ai over https.
     *
     * Hand-parsed rather than routed through `Uri.parse` for the same JVM-testability reason as
     * [isCodePath]. Only the pieces that decide the answer are extracted, and anything that does
     * not parse cleanly falls out as null - the conservative answer everywhere this is used.
     */
    fun claudePath(url: String?): String? {
        if (url == null) return null
        if (!url.startsWith(HTTPS_PREFIX, ignoreCase = true)) return null
        val rest = url.substring(HTTPS_PREFIX.length)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (authorityEnd < 0) rest else rest.substring(0, authorityEnd)
        // Drop userinfo and port: neither changes which host is being talked to.
        val host = authority.substringAfterLast('@').substringBefore(':')
        if (!host.equals(CLAUDE_HOST, ignoreCase = true)) return null
        if (authorityEnd < 0) return "/"
        val tail = rest.substring(authorityEnd)
        // "https://claude.ai?x=1" and "https://claude.ai#y" both have an empty path.
        if (!tail.startsWith("/")) return "/"
        return tail.substringBefore('?').substringBefore('#')
    }

    private const val HTTPS_PREFIX = "https://"

    fun decide(uri: Uri?): Decision {
        val scheme = uri?.scheme?.lowercase()
        val host = uri?.host?.lowercase().orEmpty()
        if (uri == null || host.isEmpty()) return Decision.External
        if (isGoogleSignIn(uri, host)) return Decision.BlockedGoogleSignIn
        if (scheme != "https" && scheme != "http") return Decision.External
        return if (isInApp(host)) Decision.InApp else Decision.External
    }

    private fun isInApp(host: String): Boolean =
        host == CLAUDE_HOST ||
            host.endsWith(".$CLAUDE_HOST") ||
            host == "anthropic.com" ||
            host.endsWith(".anthropic.com") ||
            host == ASSET_HOST

    private fun isGoogleSignIn(uri: Uri, host: String): Boolean {
        if (host == "accounts.google.com" || host.endsWith(".accounts.google.com")) return true
        val path = uri.path?.lowercase().orEmpty()
        if (host.endsWith("google.com") && (path.contains("oauth") || path.contains("signin"))) {
            return true
        }
        // A claude.ai-hosted OAuth entry point that names Google. Scoped this tightly on
        // purpose: a bare "path contains oauth2" rule would also catch claude.ai's own API
        // endpoints and break the app's normal operation to prevent a problem it does not have.
        return path.contains("oauth") && uri.toString().lowercase().contains("google")
    }
}
