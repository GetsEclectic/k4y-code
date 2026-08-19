package com.k4y.code.script

/**
 * Builds the five document-start scripts K4y Code registers on every WebView, in order.
 *
 * Pure by design - no Android types, no I/O - because this is the one piece whose exact output
 * bytes decide whether the userscript runs at all, and a pure function is the only kind you can
 * pin with a fast JVM test. `ScriptAssemblerTest` asserts the userscript survives byte for byte.
 *
 * [PATH_GUARD] references `UrlPolicy.CODE_PATH_REGEX_JS`, which is a `const` and therefore
 * inlined by the compiler: the `/code` rule has one definition, and this object still carries no
 * runtime dependency on anything that touches an Android type.
 *
 * ## Why the userscript gets wrapped
 *
 * `WebViewCompat.addDocumentStartJavaScript`'s `allowedOriginRules` is origin-granular: it can
 * say `https://claude.ai` and it cannot say `https://claude.ai/code*`, which is the userscript's
 * own `@match`. Every other page on the origin - the chat app, settings, the login flow - would
 * otherwise get a stylesheet and a set of capture-phase listeners built for `/code`. The path
 * guard restores the `@match` semantics that the API cannot express.
 *
 * Wrapping is also exactly what Violentmonkey does (it runs a userscript inside a function),
 * which is why the script already publishes every cross-module value as an explicit
 * `window.__ccm*` global instead of relying on top-level scope.
 */
object ScriptAssembler {

    /** Placeholder the prelude asset carries for the app-seeded module flags. */
    const val FLAGS_PLACEHOLDER: String = "%%CCM_FLAGS_JSON%%"

    /** Placeholder the marker asset carries for the running userscript version. */
    const val VERSION_PLACEHOLDER: String = "%%CCM_VERSION%%"

    /**
     * Placeholders the menu-button asset carries.
     *
     * The path regex is substituted rather than duplicated in JS so the `/code` rule keeps a
     * single definition ([com.k4y.code.web.UrlPolicy.CODE_PATH_REGEX_JS]); the accent and the
     * label are substituted because both are app state the page cannot know - which of the two
     * accounts is loaded, and the one accessibility label this app's menu answers to.
     */
    const val CODE_PATH_REGEX_PLACEHOLDER: String = "%%CCM_CODE_PATH_REGEX%%"
    const val ACCENT_PLACEHOLDER: String = "%%CCM_ACCENT%%"
    const val LABEL_PLACEHOLDER: String = "%%CCM_LABEL%%"

    /**
     * The path guard. Kept as a constant so the test can assert on the real thing rather than
     * a copy that can drift.
     *
     * `window.__ccmInject` is set on both branches. That flag is not decoration: it is the only
     * way anything outside the page can tell "the 212KB payload was delivered and executed" from
     * "the registration silently did not stick", which is precisely what the instrumentation
     * test and the emulator gate need to distinguish.
     */
    const val PATH_GUARD: String =
        ";(function(){\n" +
            "if (!" + com.k4y.code.web.UrlPolicy.CODE_PATH_REGEX_JS + ".test(location.pathname)) {\n" +
            "  try { window.__ccmInject = { ran: false, reason: 'path', path: location.pathname }; } catch (e) {}\n" +
            "  console.log('CCM_INJECT ran=false reason=path');\n" +
            "  return;\n" +
            "}\n" +
            "try { window.__ccmInject = { ran: true, path: location.pathname }; } catch (e) {}\n"

    /**
     * The closer.
     *
     * The leading newline is load-bearing and is NOT cosmetic: the userscript's last line could
     * one day be a `//` line comment, and without a newline in front of `})();` that comment
     * would swallow the closer and the whole wrapped script would be a syntax error. Cheaper to
     * always emit the newline than to remember this the one time it matters.
     */
    const val CLOSER: String = "\n})();"

    /** The prelude, with the app's module-flag state substituted in. */
    fun prelude(preludeTemplate: String, flagsJson: String): String =
        preludeTemplate.replace(FLAGS_PLACEHOLDER, flagsJson)

    /** The userscript, wrapped in the path guard. [userscript] is emitted byte for byte. */
    fun wrap(userscript: String): String = PATH_GUARD + userscript + CLOSER

    /** The trailing marker, with the running userscript version substituted in. */
    fun marker(markerTemplate: String, version: String): String =
        markerTemplate.replace(VERSION_PLACEHOLDER, version)

    /**
     * The menu button, with the path rule, the account accent and the menu label substituted in.
     *
     * [accentCss] is a CSS colour, e.g. `#D97757`.
     */
    fun menuButton(menuButtonTemplate: String, accentCss: String, label: String): String =
        menuButtonTemplate
            .replace(CODE_PATH_REGEX_PLACEHOLDER, com.k4y.code.web.UrlPolicy.CODE_PATH_REGEX_JS)
            .replace(ACCENT_PLACEHOLDER, accentCss)
            .replace(LABEL_PLACEHOLDER, label)

    /**
     * The full pipeline, in registration order. `addDocumentStartJavaScript` runs registered
     * scripts in the order they were added, so this list IS the execution order: seed the
     * environment, run the userscript, report what happened, ask the page which account is
     * signed in, then mount the app's own button.
     *
     * The button goes LAST for a reason. It inserts a node into the composer's control row, and
     * the userscript restyles that row (its rule 16 compacts every control in it); mounting
     * before the stylesheet existed would flash a full-size button into a row that is about to
     * shrink around it.
     */
    fun assemble(
        preludeTemplate: String,
        userscript: String,
        markerTemplate: String,
        accountEmailScript: String,
        menuButtonTemplate: String,
        flagsJson: String,
        version: String,
        accentCss: String,
        menuLabel: String,
    ): List<String> = listOf(
        prelude(preludeTemplate, flagsJson),
        wrap(userscript),
        marker(markerTemplate, version),
        // The account-email resolver carries no placeholders - it asks the page a question the
        // app cannot answer for it - so it is passed through verbatim rather than rendered.
        // Its position is not load-bearing either; it touches no layout and mounts nothing.
        accountEmailScript,
        menuButton(menuButtonTemplate, accentCss, menuLabel),
    )

    /**
     * Renders a flag map as the JSON object literal the prelude expects.
     *
     * Hand-rolled rather than pulling in a JSON library: the value space is `Map<String,
     * Boolean>` with keys this app defines, so there is nothing to escape and no parser to
     * misconfigure. Keys are emitted in the map's iteration order for a stable, diffable result.
     */
    fun flagsJson(flags: Map<String, Boolean>): String =
        flags.entries.joinToString(separator = ",", prefix = "{", postfix = "}") { (key, value) ->
            "\"${key.replace("\\", "\\\\").replace("\"", "\\\"")}\":$value"
        }
}
