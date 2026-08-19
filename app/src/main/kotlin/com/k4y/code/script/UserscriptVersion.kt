package com.k4y.code.script

/**
 * Semver comparison for userscript `@version` strings.
 *
 * Exists because the obvious implementation - comparing the strings - is wrong in a way that
 * silently stops updates forever: `"1.133.0" < "1.99.0"` lexicographically, because '1' sorts
 * before '9' at the second component. The userscript is already past 1.99.0, so a string
 * compare would treat every future release as a downgrade and never accept one.
 *
 * Components are compared numerically, left to right, missing components as 0 (so `1.2` and
 * `1.2.0` are equal). Anything that is not a dot-separated run of digits is unparseable, and
 * unparseable never wins: [isNewer] returns false rather than guessing.
 */
object UserscriptVersion {

    private val COMPONENT = Regex("^\\d+$")

    /**
     * Splits a version into its numeric components, or returns null if it is not a plain
     * dot-separated numeric version. Leading/trailing whitespace is tolerated because that is
     * what a metadata-block line hands us; a `-beta` suffix is not, deliberately - we would
     * rather refuse an update than mis-order a prerelease.
     */
    fun parse(version: String?): List<Int>? {
        val trimmed = version?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('.')
        if (parts.isEmpty()) return null
        val components = ArrayList<Int>(parts.size)
        for (part in parts) {
            if (!COMPONENT.matches(part)) return null
            val value = part.toIntOrNull() ?: return null
            components.add(value)
        }
        return components
    }

    /**
     * Standard comparator contract over two parseable versions. Throws
     * [IllegalArgumentException] if either side is unparseable - callers that cannot tolerate
     * that should use [isNewer], which folds unparseable into "no".
     */
    fun compare(a: String?, b: String?): Int {
        val left = parse(a) ?: throw IllegalArgumentException("unparseable version: $a")
        val right = parse(b) ?: throw IllegalArgumentException("unparseable version: $b")
        val size = maxOf(left.size, right.size)
        for (i in 0 until size) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    /**
     * True only when [candidate] is STRICTLY newer than [current] and both parse.
     *
     * Strictly-greater is the point: it means a rollback published to the public repo does not
     * silently roll the app back too. Getting an older userscript is a deliberate act - the
     * menu's "revert to bundled" - not something an unattended background fetch can do.
     */
    fun isNewer(candidate: String?, current: String?): Boolean {
        val left = parse(candidate) ?: return false
        val right = parse(current) ?: return false
        val size = maxOf(left.size, right.size)
        for (i in 0 until size) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l > r
        }
        return false
    }
}
