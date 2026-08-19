package com.k4y.code

import java.io.File

/**
 * Locates files under `app/src/main/assets/` from a JVM unit test.
 *
 * These tests deliberately read the REAL bundled userscript rather than a fixture. A fixture
 * would only prove the validator agrees with the fixture; the thing worth knowing is that the
 * 212KB file actually shipping in the APK clears every gate the app puts in front of it, so a
 * future `tools/sync-bundled-userscript.sh` run that pulls a reshaped script fails here rather
 * than on Ben's phone.
 *
 * Gradle runs unit tests with the module directory as the working directory, but that is a
 * default rather than a guarantee, so the lookup walks up a few levels before giving up.
 */
object TestAssets {

    fun file(name: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val tried = mutableListOf<String>()
        repeat(5) {
            val current = dir ?: return@repeat
            val candidate = File(current, "src/main/assets/$name")
            tried += candidate.path
            if (candidate.isFile) return candidate
            val nested = File(current, "app/src/main/assets/$name")
            tried += nested.path
            if (nested.isFile) return nested
            dir = current.parentFile
        }
        throw AssertionError("could not locate asset '$name'. Tried:\n" + tried.joinToString("\n"))
    }

    fun text(name: String): String = file(name).readText()
}
