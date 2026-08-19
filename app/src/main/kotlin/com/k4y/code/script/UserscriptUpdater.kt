package com.k4y.code.script

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps the cached userscript in step with the public repo.
 *
 * Runs at most once every [MIN_INTERVAL_MS] on app start (and on demand from the menu), does a
 * conditional GET, and installs the body only if it validates AND its version is strictly newer
 * than what is live.
 *
 * ## Why no auto-rollback
 *
 * A bad userscript breaks a PAGE, not the process. There is no crash to detect, so crash-loop
 * rollback machinery would be paying maintenance for a failure mode that does not occur. The
 * recovery is the menu's "revert to bundled", which is one tap and always works.
 *
 * ## Why an update never applies to the page you are looking at
 *
 * `ScriptHandler.remove()` affects subsequent navigations only, and a document-start script
 * cannot be retrofitted onto a document that has already started. So a successful update is
 * reported as "restart to apply", and the menu's Reload - which rebuilds the WebView from
 * scratch - is what actually applies it without killing the app.
 *
 * The HTTP call is behind [Fetcher] so the policy above is testable without a network.
 */
class UserscriptUpdater(
    private val repository: UserscriptRepository,
    private val fetcher: Fetcher = HttpFetcher(),
    private val now: () -> Long = System::currentTimeMillis,
) {

    /** One conditional GET. Implementations must not throw for a non-200; return [Failed]. */
    fun interface Fetcher {
        fun get(url: String, etag: String?): FetchResult
    }

    sealed interface FetchResult {
        data class Body(val text: String, val etag: String?, val byteSize: Int) : FetchResult
        data object NotModified : FetchResult
        data class Failed(val reason: String) : FetchResult
    }

    sealed interface Outcome {
        /** A strictly-newer userscript is cached and will apply on the next WebView build. */
        data class Updated(val from: String, val to: String) : Outcome
        data object AlreadyCurrent : Outcome
        data object Skipped : Outcome
        data class Failed(val reason: String) : Outcome
    }

    /**
     * @param force bypasses the [MIN_INTERVAL_MS] throttle (the menu's "check now").
     */
    suspend fun check(force: Boolean): Outcome = withContext(Dispatchers.IO) {
        val meta = repository.meta()
        val timestamp = now()
        if (!force && meta != null && timestamp - meta.fetchedAt < MIN_INTERVAL_MS) {
            return@withContext Outcome.Skipped
        }
        val liveVersion = repository.current().version
        when (val result = fetcher.get(SCRIPT_URL, meta?.etag)) {
            is FetchResult.NotModified -> {
                repository.touchFetchedAt(timestamp)
                Outcome.AlreadyCurrent
            }

            is FetchResult.Failed -> Outcome.Failed(result.reason)

            is FetchResult.Body -> {
                when (val validation = UserscriptValidator.validate(result.text, result.byteSize)) {
                    is UserscriptValidator.Result.Invalid -> Outcome.Failed(validation.reason)
                    is UserscriptValidator.Result.Valid -> {
                        if (!UserscriptVersion.isNewer(validation.version, liveVersion)) {
                            repository.touchFetchedAt(timestamp)
                            Outcome.AlreadyCurrent
                        } else {
                            try {
                                val installed = repository.install(result.text, result.etag, timestamp)
                                Log.i(TAG, "userscript updated $liveVersion -> $installed")
                                Outcome.Updated(from = liveVersion, to = installed)
                            } catch (e: IOException) {
                                Outcome.Failed(e.message ?: "install failed")
                            }
                        }
                    }
                }
            }
        }
    }

    /** Plain `HttpURLConnection`. No HTTP client dependency for one conditional GET a day. */
    class HttpFetcher(
        private val connectTimeoutMs: Int = 15_000,
        private val readTimeoutMs: Int = 30_000,
    ) : Fetcher {
        override fun get(url: String, etag: String?): FetchResult {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "text/plain, */*")
                    if (etag != null) setRequestProperty("If-None-Match", etag)
                }
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> FetchResult.NotModified
                    HttpURLConnection.HTTP_OK -> {
                        // Read as bytes so the reported size is what actually arrived, which is
                        // what makes the truncation check mean something.
                        val bytes = connection.inputStream.use { it.readBytes() }
                        FetchResult.Body(
                            text = String(bytes, Charsets.UTF_8),
                            etag = connection.getHeaderField("ETag"),
                            byteSize = bytes.size,
                        )
                    }

                    else -> FetchResult.Failed("HTTP $code")
                }
            } catch (e: IOException) {
                FetchResult.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                connection?.disconnect()
            }
        }
    }

    companion object {
        private const val TAG = "K4yCode"

        const val SCRIPT_URL: String =
            "https://raw.githubusercontent.com/GetsEclectic/claude-code-mobile-userscript/main/claude-code-mobile.user.js"

        /** Six hours. The userscript ships a few times a week at most. */
        const val MIN_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L
    }
}
