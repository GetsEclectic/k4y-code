package com.k4y.code.script

/**
 * Gate every candidate userscript has to clear before it is allowed to replace the cached one.
 *
 * The threat is not malice, it is mundane: a captive-portal HTML page, a GitHub 404 body, a
 * truncated download from a dropped connection. Any of those written over `current.js` bricks
 * the app's whole reason to exist until someone reinstalls, and it would do so silently -
 * a broken userscript throws inside the page, not in the app.
 *
 * So the update path accepts a body only if it looks unmistakably like THE userscript.
 */
object UserscriptValidator {

    /** Smallest plausible body. The real script is ~212KB; 50KB is a generous floor. */
    const val MIN_BYTES: Int = 50 * 1024

    /** Largest plausible body, a sanity bound against a pathological response. */
    const val MAX_BYTES: Int = 2 * 1024 * 1024

    private const val HEADER = "// ==UserScript=="

    /** The `@match` the script must claim. Anything else is not the script we want. */
    private const val REQUIRED_MATCH = "https://claude.ai/code"

    private val VERSION_LINE = Regex("""^//\s*@version\s+(\S+)\s*$""", RegexOption.MULTILINE)
    private val MATCH_LINE = Regex("""^//\s*@match\s+(\S+)\s*$""", RegexOption.MULTILINE)

    sealed interface Result {
        data class Valid(val version: String) : Result
        data class Invalid(val reason: String) : Result
    }

    /**
     * Validates a candidate body.
     *
     * [text] is the decoded body; [byteSize] is its encoded size, passed separately so the
     * caller can report the real number of bytes it received rather than a re-encoded
     * approximation. When omitted it is computed as UTF-8.
     */
    fun validate(text: String, byteSize: Int = text.toByteArray(Charsets.UTF_8).size): Result {
        if (byteSize < MIN_BYTES) {
            return Result.Invalid("too small: $byteSize bytes (min $MIN_BYTES) - likely truncated")
        }
        if (byteSize > MAX_BYTES) {
            return Result.Invalid("too large: $byteSize bytes (max $MAX_BYTES)")
        }
        // A UTF-8 BOM is the one leading byte sequence we forgive; anything else in front of
        // the header means this is not a userscript (an HTML error page starts with "<").
        val body = text.removePrefix("\uFEFF")
        if (!body.startsWith(HEADER)) {
            val head = body.take(40).replace('\n', ' ')
            return Result.Invalid("does not start with \"$HEADER\" (starts with: \"$head\")")
        }
        val matches = MATCH_LINE.findAll(body).map { it.groupValues[1] }.toList()
        if (matches.none { it.startsWith(REQUIRED_MATCH) }) {
            return Result.Invalid("no @match for $REQUIRED_MATCH (found: $matches)")
        }
        val version = readVersion(body)
            ?: return Result.Invalid("no parseable @version in the metadata block")
        return Result.Valid(version)
    }

    /**
     * Reads and validates the `@version` value, or null when it is missing or not a plain
     * numeric semver. Shared with [UserscriptRepository], which needs the version of a body
     * it already trusts.
     */
    fun readVersion(text: String): String? {
        val raw = VERSION_LINE.find(text.removePrefix("\uFEFF"))?.groupValues?.get(1) ?: return null
        return if (UserscriptVersion.parse(raw) != null) raw else null
    }
}
