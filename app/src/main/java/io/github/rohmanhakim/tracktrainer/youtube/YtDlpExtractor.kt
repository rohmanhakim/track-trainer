package io.github.rohmanhakim.tracktrainer.youtube

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import io.github.rohmanhakim.tracktrainer.library.extractYouTubeVideoId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * yt-dlp-backed [Extractor] (D2 fallback, activated by gate G1).
 *
 * Delegates to the yt-dlp binary bundled by youtubedl-android: `--dump-json` with a muxed-stream
 * format selector at or below 720p (D3 quality ceiling — no A/V muxing in V1). When extraction
 * fails, the bundled binary is refreshed via [YoutubeDL.updateYoutubeDL] and the resolve retried
 * once (rate-limited) — R1's "updates within hours" mitigation, wired into production here.
 * Previously only the debug spike exercised the update; the 2026-12-13 SABR-only rollout (yt-dlp
 * #12482) left the stale bundled binary with no muxed formats at all until it was refreshed.
 *
 * Errors surface as [ExtractionException] — same contract as [Extractor], swap-compatible at gate G1.
 */
class YtDlpExtractor(private val context: Context) : Extractor {

    private companion object {
        private const val TAG = "YtDlpExtractor"

        /** R1: one refresh attempt per day — a policy wall must not re-download the binary per tap. */
        private const val UPDATE_COOLDOWN_MS = 24 * 60 * 60 * 1000L

        @Volatile
        private var initialized = false

        @Volatile
        private var lastUpdateAttemptMs = 0L

        fun ensureInitialized(ctx: Context) {
            if (!initialized) {
                synchronized(this) {
                    if (!initialized) {
                        YoutubeDL.getInstance().init(ctx)
                        initialized = true
                    }
                }
            }
        }
    }

    override suspend fun resolve(watchUrl: String): ResolvedVideo =
        withContext(Dispatchers.IO) {
            ensureInitialized(context)
            val info = fetchInfo(watchUrl)
            val videoId = info.id ?: extractYouTubeVideoId(watchUrl)
                ?: throw ExtractionException("No video id in yt-dlp response for $watchUrl")
            val title = info.title ?: info.fulltitle ?: ""
            // duration is seconds (yt-dlp / --dump-json convention).
            val durationMs = info.duration.toLong() * 1000
            val streamUrl = info.url
                ?: throw ExtractionException("No playable URL in yt-dlp response for $watchUrl")
            // Thumbnail is best-effort: a missing thumbnail never fails the resolve.
            val thumbnailUrl = info.thumbnail
            ResolvedVideo(
                videoId,
                title,
                durationMs,
                info.formatId ?: "unknown",
                streamUrl,
                thumbnailUrl,
            )
        }

    /**
     * Extraction with one update-and-retry when it fails. Only extraction failures trigger a
     * refresh — mapping errors above are contract bugs or policy walls, not stale-binary
     * symptoms. Cancellation propagates untouched so structured concurrency survives.
     *
     * Broad `catch (Exception)` is deliberate: yt-dlp surfaces heterogeneous failures
     * (YoutubeDLException, IO, JSON mapping) and all of them warrant the refresh path —
     * CancellationException is rethrown before anything else.
     */
    private fun fetchInfo(watchUrl: String): VideoInfo {
        try {
            return getInfo(watchUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (refreshYoutubeDl()) {
                try {
                    return getInfo(watchUrl)
                } catch (retry: CancellationException) {
                    throw retry
                } catch (retry: Exception) {
                    Log.e(TAG, "Extraction failed after yt-dlp update for $watchUrl", retry)
                    throw ExtractionException("Failed to resolve YouTube URL: $watchUrl", retry)
                }
            }
            Log.e(TAG, "Extraction failed for $watchUrl", e)
            throw ExtractionException("Failed to resolve YouTube URL: $watchUrl", e)
        }
    }

    private fun getInfo(watchUrl: String): VideoInfo {
        val request = YoutubeDLRequest(watchUrl)
            .addOption("-f", "best[height<=720]/best")
            .addOption("--no-playlist")
        return YoutubeDL.getInstance().getInfo(request)
    }

    /**
     * Refreshes the bundled yt-dlp binary (D2 / R1 mitigation), at most once per
     * [UPDATE_COOLDOWN_MS]. Returns true when a refresh completed and a retry is worthwhile.
     */
    private fun refreshYoutubeDl(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastUpdateAttemptMs < UPDATE_COOLDOWN_MS) return false
        lastUpdateAttemptMs = now
        return try {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            Log.i(TAG, "yt-dlp update: $status")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "yt-dlp update failed", e)
            false
        }
    }
}