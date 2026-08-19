package com.k4y.code.script

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Owns the userscript bytes: which copy is live, how a downloaded one replaces it, and how to
 * get back to the copy that shipped in the APK.
 *
 * On-disk layout under [dir] (in practice `filesDir/userscript`):
 *
 *  - `current.js`       the downloaded userscript, when there is one
 *  - `current.json`     its metadata (version, ETag, fetch time)
 *  - `incoming.js.tmp`  the staging file a download writes into
 *
 * Resolution order is `current.js` then the bundled asset, so a fresh install and a
 * "revert to bundled" both land in the same, always-working state.
 *
 * ## Why the swap is done this way
 *
 * `renameTo` within one filesystem is atomic, so a process death mid-update leaves either the
 * old `current.js` or the new one - never a half-written file that would throw inside the page
 * with no clue why. The `fsync` before the rename is what makes that true across a power loss
 * rather than only across a process kill.
 *
 * Metadata is written AFTER the script, and a metadata file that cannot be read is recovered
 * from rather than fatal: the script itself carries its own `@version`, so the only thing a
 * lost `current.json` really costs is the ETag (one unconditional refetch).
 *
 * ## Deliberately synchronous
 *
 * Reading ~212KB off internal storage takes single-digit milliseconds, and doing it inline in
 * `onCreate` (inside a `StrictMode.allowThreadDiskReads`) removes an entire class of ordering
 * bug: `WebViewCompat.setProfile` and `addDocumentStartJavaScript` both have to happen before
 * the WebView ever navigates, so "the scripts are already in hand when the WebView is built"
 * is worth far more here than the milliseconds an async load would save.
 *
 * [bundled] is a supplier rather than an `AssetManager` so the whole class stays JVM-testable.
 */
class UserscriptRepository(
    private val dir: File,
    private val bundled: () -> String,
) {

    /** A userscript body plus where it came from. */
    data class Loaded(
        val text: String,
        val version: String,
        val source: Source,
    )

    enum class Source { BUNDLED, DOWNLOADED }

    /** Metadata for the downloaded copy. Absent when the bundled asset is live. */
    data class Meta(
        val version: String,
        val etag: String?,
        val fetchedAt: Long,
    )

    private val currentFile: File get() = File(dir, "current.js")
    private val metaFile: File get() = File(dir, "current.json")
    private val incomingFile: File get() = File(dir, "incoming.js.tmp")
    private val metaTmpFile: File get() = File(dir, "current.json.tmp")

    /**
     * The userscript that should run right now.
     *
     * Never throws for a bad cache: an unreadable or non-validating `current.js` is discarded
     * and the bundled asset is returned instead. The bundled asset failing IS fatal - it means
     * the APK itself is broken, which no runtime recovery can paper over.
     */
    fun current(): Loaded {
        val cached = readCached()
        if (cached != null) return cached
        val text = bundled()
        val version = UserscriptValidator.readVersion(text)
            ?: error("bundled userscript asset has no parseable @version - the APK is broken")
        return Loaded(text, version, Source.BUNDLED)
    }

    /** The version of the copy that shipped in the APK. */
    fun bundledVersion(): String =
        UserscriptValidator.readVersion(bundled())
            ?: error("bundled userscript asset has no parseable @version - the APK is broken")

    /**
     * Metadata for the downloaded copy, or null when there is none (or it is unreadable, in
     * which case it is treated as absent - see the class docs).
     */
    fun meta(): Meta? {
        if (!currentFile.isFile) return null
        val parsed = runCatching { parseMeta(metaFile.readText()) }.getOrNull()
        if (parsed != null) return parsed
        // Corrupt or missing metadata beside a readable script: re-derive what we can from the
        // script itself and treat the ETag as unknown, which costs one unconditional refetch.
        val version = runCatching { UserscriptValidator.readVersion(currentFile.readText()) }.getOrNull()
            ?: return null
        return Meta(version = version, etag = null, fetchedAt = 0L)
    }

    /**
     * Atomically replaces the cached userscript.
     *
     * The body is validated first, so an HTML error page or a truncated download can never
     * reach `current.js`. Returns the version that is now live.
     */
    @Throws(IOException::class)
    fun install(text: String, etag: String?, now: Long): String {
        val result = UserscriptValidator.validate(text)
        val version = when (result) {
            is UserscriptValidator.Result.Valid -> result.version
            is UserscriptValidator.Result.Invalid ->
                throw IOException("refusing to install userscript: ${result.reason}")
        }
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("cannot create userscript cache dir: $dir")
        }
        writeAndSync(incomingFile, text)
        if (!incomingFile.renameTo(currentFile)) {
            // renameTo does not overwrite on every filesystem/API level. Delete and retry once
            // rather than silently leaving the stale script live.
            currentFile.delete()
            if (!incomingFile.renameTo(currentFile)) {
                incomingFile.delete()
                throw IOException("cannot swap userscript into place: $currentFile")
            }
        }
        writeMeta(Meta(version = version, etag = etag, fetchedAt = now))
        return version
    }

    /** Records a 304: the cached copy is still current, only its freshness stamp moves. */
    fun touchFetchedAt(now: Long) {
        val existing = meta() ?: return
        runCatching { writeMeta(existing.copy(fetchedAt = now)) }
    }

    /**
     * Drops the downloaded copy so the bundled asset becomes live again.
     *
     * This is the one-tap answer to "the new userscript broke the page". It is deliberately the
     * ONLY rollback: a bad userscript breaks a page, not the process, so there is nothing for
     * crash-loop detection to detect and no automatic rollback worth the machinery.
     */
    fun revertToBundled() {
        currentFile.delete()
        metaFile.delete()
        incomingFile.delete()
        metaTmpFile.delete()
    }

    private fun readCached(): Loaded? {
        if (!currentFile.isFile) return null
        val text = runCatching { currentFile.readText() }.getOrNull() ?: return null
        val result = UserscriptValidator.validate(text)
        if (result !is UserscriptValidator.Result.Valid) {
            // A cached script that no longer validates is worse than no cache: discard it so
            // the next start does not keep paying to re-discover the same corruption.
            revertToBundled()
            return null
        }
        return Loaded(text, result.version, Source.DOWNLOADED)
    }

    private fun writeAndSync(target: File, text: String) {
        FileOutputStream(target).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
    }

    private fun writeMeta(meta: Meta) {
        writeAndSync(metaTmpFile, renderMeta(meta))
        if (!metaTmpFile.renameTo(metaFile)) {
            metaFile.delete()
            if (!metaTmpFile.renameTo(metaFile)) {
                metaTmpFile.delete()
            }
        }
    }

    // Metadata is three scalars this class both writes and reads. A hand-rolled `key=value`
    // format keeps org.json (and its Android-only shape) out of a class that is otherwise pure
    // JVM and therefore fast to test. The .json extension is historical-looking but the format
    // is deliberately dumber than JSON: no nesting, no escaping needed, nothing to get wrong.
    private fun renderMeta(meta: Meta): String = buildString {
        append("version=").append(meta.version).append('\n')
        append("etag=").append(meta.etag.orEmpty()).append('\n')
        append("fetchedAt=").append(meta.fetchedAt).append('\n')
    }

    private fun parseMeta(text: String): Meta? {
        val map = text.lineSequence()
            .filter { it.contains('=') }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        val version = map["version"]?.takeIf { UserscriptVersion.parse(it) != null } ?: return null
        val fetchedAt = map["fetchedAt"]?.toLongOrNull() ?: return null
        return Meta(
            version = version,
            etag = map["etag"]?.takeIf { it.isNotBlank() },
            fetchedAt = fetchedAt,
        )
    }
}
