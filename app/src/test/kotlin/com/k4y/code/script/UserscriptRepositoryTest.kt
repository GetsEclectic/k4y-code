package com.k4y.code.script

import com.k4y.code.TestAssets
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserscriptRepositoryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val bundled: String by lazy { TestAssets.text("claude-code-mobile.user.js") }

    private fun repo(dir: File = temp.root) = UserscriptRepository(dir) { bundled }

    /** A downloaded copy differing from the bundled one, still valid. */
    private fun downloadedVariant(version: String): String =
        bundled.replace(Regex("""(?m)^//\s*@version\s+\S+\s*$"""), "// @version      $version")

    @Test
    fun `a fresh install falls back to the bundled asset`() {
        val loaded = repo().current()
        assertEquals(UserscriptRepository.Source.BUNDLED, loaded.source)
        assertEquals(bundled, loaded.text)
        assertEquals(repo().bundledVersion(), loaded.version)
        assertNull(repo().meta())
    }

    @Test
    fun `an installed script becomes current`() {
        val r = repo()
        val body = downloadedVariant("9.0.0")
        val version = r.install(body, etag = "\"abc123\"", now = 1_700_000_000_000L)

        assertEquals("9.0.0", version)
        val loaded = r.current()
        assertEquals(UserscriptRepository.Source.DOWNLOADED, loaded.source)
        assertEquals("9.0.0", loaded.version)
        assertEquals(body, loaded.text)
    }

    @Test
    fun `install leaves no staging file behind`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = null, now = 1L)
        assertFalse(File(temp.root, "incoming.js.tmp").exists())
        assertFalse(File(temp.root, "current.json.tmp").exists())
        assertTrue(File(temp.root, "current.js").isFile)
        assertTrue(File(temp.root, "current.json").isFile)
    }

    @Test
    fun `install over an existing script replaces it`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 1L)
        r.install(downloadedVariant("9.1.0"), etag = "two", now = 2L)

        assertEquals("9.1.0", r.current().version)
        assertEquals("two", r.meta()?.etag)
        assertEquals(2L, r.meta()?.fetchedAt)
    }

    @Test
    fun `metadata round-trips`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "\"W/etag-value\"", now = 1_234_567L)
        val meta = r.meta()
        assertNotNull(meta)
        assertEquals("9.0.0", meta!!.version)
        assertEquals("\"W/etag-value\"", meta.etag)
        assertEquals(1_234_567L, meta.fetchedAt)
    }

    @Test
    fun `a null etag round-trips as null rather than as an empty string`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = null, now = 5L)
        assertNull(r.meta()?.etag)
    }

    /**
     * Metadata is the recoverable half. A corrupt `current.json` beside a good `current.js`
     * costs one unconditional refetch (etag unknown), not the cached script.
     */
    @Test
    fun `corrupt metadata is recovered from the script itself`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 7L)
        File(temp.root, "current.json").writeText("{{{ not our format at all")

        val meta = r.meta()
        assertNotNull(meta)
        assertEquals("9.0.0", meta!!.version)
        assertNull(meta.etag)
        assertEquals(0L, meta.fetchedAt)
        // The script itself is untouched and still live.
        assertEquals(UserscriptRepository.Source.DOWNLOADED, r.current().source)
        assertEquals("9.0.0", r.current().version)
    }

    @Test
    fun `missing metadata is recovered from the script itself`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 7L)
        assertTrue(File(temp.root, "current.json").delete())
        assertEquals("9.0.0", r.meta()?.version)
        assertEquals(UserscriptRepository.Source.DOWNLOADED, r.current().source)
    }

    /**
     * A cached script that no longer validates is not merely ignored, it is deleted: leaving it
     * in place would make every subsequent start pay to rediscover the same corruption.
     */
    @Test
    fun `a corrupt cached script is discarded and the bundled asset takes over`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 7L)
        File(temp.root, "current.js").writeText("<!DOCTYPE html><html>proxy error</html>")

        val loaded = r.current()
        assertEquals(UserscriptRepository.Source.BUNDLED, loaded.source)
        assertEquals(bundled, loaded.text)
        assertFalse("corrupt cache should be deleted", File(temp.root, "current.js").exists())
        assertFalse(File(temp.root, "current.json").exists())
    }

    @Test
    fun `install refuses a body that does not validate`() {
        val r = repo()
        val error = runCatching { r.install("<html>404</html>", etag = null, now = 1L) }
            .exceptionOrNull()
        assertTrue("expected IOException, got $error", error is IOException)
        assertFalse(File(temp.root, "current.js").exists())
        assertFalse(File(temp.root, "incoming.js.tmp").exists())
        assertEquals(UserscriptRepository.Source.BUNDLED, r.current().source)
    }

    @Test
    fun `revertToBundled removes every cached file`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 7L)
        r.revertToBundled()

        assertEquals(UserscriptRepository.Source.BUNDLED, r.current().source)
        assertNull(r.meta())
        assertEquals(
            "cache dir should be empty",
            emptyList<String>(),
            temp.root.list()?.sorted().orEmpty(),
        )
    }

    @Test
    fun `revertToBundled on a fresh install is a no-op rather than an error`() {
        val r = repo()
        r.revertToBundled()
        assertEquals(UserscriptRepository.Source.BUNDLED, r.current().source)
    }

    @Test
    fun `touchFetchedAt moves only the freshness stamp`() {
        val r = repo()
        r.install(downloadedVariant("9.0.0"), etag = "one", now = 7L)
        r.touchFetchedAt(99L)

        val meta = r.meta()!!
        assertEquals("9.0.0", meta.version)
        assertEquals("one", meta.etag)
        assertEquals(99L, meta.fetchedAt)
    }

    @Test
    fun `touchFetchedAt with no cached script is a no-op`() {
        val r = repo()
        r.touchFetchedAt(99L)
        assertNull(r.meta())
    }

    @Test
    fun `install creates the cache directory when it does not exist`() {
        val nested = File(temp.root, "userscript/nested")
        assertFalse(nested.exists())
        val r = repo(nested)
        r.install(downloadedVariant("9.0.0"), etag = null, now = 1L)
        assertEquals("9.0.0", r.current().version)
    }
}
