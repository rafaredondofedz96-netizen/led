package com.example.spotify

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class TrackBeatData(
    val trackId: String,
    val bpm: Float,
    val energy: Float = 0.72f,
    val beatStartsMs: LongArray = LongArray(0),
    val sourceLabel: String = "BPM Música",
)

/**
 * Resolves exact song BPM and beat timestamps from currently playing track metadata
 * WITHOUT requesting or using microphone/audio-capture permissions:
 * 1) Spotify Audio Analysis (exact beat timestamps + tempo, if allowed by the Spotify app)
 * 2) Spotify Audio Features (tempo + energy, if allowed)
 * 3) Deezer Public Track API fallback (free unauthenticated artist+title lookup -> real BPM)
 */
class TrackBeatAnalyzer(private val client: OkHttpClient) {

    private val cache = ConcurrentHashMap<String, TrackBeatData?>()

    fun getCached(trackId: String): TrackBeatData? = cache[trackId]

    fun resolveBeatData(
        track: SpotifyTrack,
        spotifyAccessToken: String?,
    ): TrackBeatData? {
        val cacheKey = track.id.ifBlank { "${track.title}|${track.artist}" }
        cache[cacheKey]?.let { return it }

        val resolved = resolveUncached(track, spotifyAccessToken)
        if (resolved != null) {
            cache[cacheKey] = resolved
        }
        return resolved
    }

    private fun resolveUncached(
        track: SpotifyTrack,
        spotifyAccessToken: String?,
    ): TrackBeatData? {
        val cleanId = track.id.trim()
        if (!spotifyAccessToken.isNullOrBlank() && cleanId.isNotBlank() && !cleanId.contains(" ")) {
            val fromAnalysis = fetchSpotifyAudioAnalysis(cleanId, spotifyAccessToken)
            if (fromAnalysis != null && fromAnalysis.bpm > 30f) {
                return fromAnalysis
            }
            val fromFeatures = fetchSpotifyAudioFeatures(cleanId, spotifyAccessToken)
            if (fromFeatures != null && fromFeatures.bpm > 30f) {
                return fromFeatures
            }
        }

        return fetchDeezerBpm(track.id, track.title, track.artist)
    }

    private fun fetchSpotifyAudioAnalysis(trackId: String, token: String): TrackBeatData? {
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/audio-analysis/$trackId")
            .header("Authorization", "Bearer $token")
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty()
                if (raw.isBlank()) return@use null
                val root = JSONObject(raw)
                val trackObj = root.optJSONObject("track")
                val tempo = trackObj?.optDouble("tempo", 0.0)?.toFloat() ?: 0f
                val beatsArr = root.optJSONArray("beats")
                val beatsMs = if (beatsArr != null && beatsArr.length() > 0) {
                    LongArray(beatsArr.length()) { i ->
                        val startSec = beatsArr.optJSONObject(i)?.optDouble("start", 0.0) ?: 0.0
                        (startSec * 1000.0).toLong().coerceAtLeast(0L)
                    }.apply { sort() }
                } else {
                    LongArray(0)
                }

                if (tempo <= 30f && beatsMs.size < 4) return@use null
                val computedTempo = if (tempo > 30f) tempo else estimateTempoFromBeats(beatsMs)
                TrackBeatData(
                    trackId = trackId,
                    bpm = computedTempo,
                    energy = 0.78f,
                    beatStartsMs = beatsMs,
                    sourceLabel = "Spotify Sync",
                )
            }
        }.getOrNull()
    }

    private fun fetchSpotifyAudioFeatures(trackId: String, token: String): TrackBeatData? {
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/audio-features/$trackId")
            .header("Authorization", "Bearer $token")
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty()
                if (raw.isBlank()) return@use null
                val json = JSONObject(raw)
                val tempo = json.optDouble("tempo", 0.0).toFloat()
                val energy = json.optDouble("energy", 0.72).toFloat().coerceIn(0.1f, 1f)
                if (tempo <= 30f) return@use null
                TrackBeatData(
                    trackId = trackId,
                    bpm = tempo,
                    energy = energy,
                    sourceLabel = "Spotify BPM",
                )
            }
        }.getOrNull()
    }

    private fun fetchDeezerBpm(trackId: String, title: String, artist: String): TrackBeatData? {
        val cleanTitle = cleanQuerySegment(title)
        val primaryArtist = cleanQuerySegment(artist.substringBefore(","))
        if (cleanTitle.isBlank()) return null

        val queries = listOfNotNull(
            if (primaryArtist.isNotBlank()) "artist:\"$primaryArtist\" track:\"$cleanTitle\"" else null,
            "$primaryArtist $cleanTitle".trim(),
        ).distinct()

        for (query in queries) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val searchReq = Request.Builder()
                .url("https://api.deezer.com/search?q=$encoded&limit=5")
                .build()

            val candidateIds = runCatching {
                client.newCall(searchReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val raw = resp.body?.string().orEmpty()
                    val data = JSONObject(raw).optJSONArray("data") ?: return@use emptyList()
                    (0 until minOf(data.length(), 5)).mapNotNull { idx ->
                        data.optJSONObject(idx)?.optLong("id", 0L)?.takeIf { it > 0L }
                    }
                }
            }.getOrDefault(emptyList())

            for (deezerTrackId in candidateIds) {
                val detailReq = Request.Builder()
                    .url("https://api.deezer.com/track/$deezerTrackId")
                    .build()

                val bpm = runCatching {
                    client.newCall(detailReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@use 0f
                        val raw = resp.body?.string().orEmpty()
                        JSONObject(raw).optDouble("bpm", 0.0).toFloat()
                    }
                }.getOrDefault(0f)

                if (bpm in 40f..230f) {
                    return TrackBeatData(
                        trackId = trackId,
                        bpm = bpm,
                        energy = 0.76f,
                        sourceLabel = "BPM Canción",
                    )
                }
            }
        }
        return null
    }

    private fun cleanQuerySegment(raw: String): String {
        return raw
            .replace(Regex("\\s*\\([^)]*\\)"), "")
            .replace(Regex("\\s*\\[[^\\]]*\\]"), "")
            .replace(Regex("\\s+-\\s+.*$"), "")
            .replace(Regex("(?i)\\b(feat\\.?|ft\\.?)\\b.*$"), "")
            .trim()
    }

    private fun estimateTempoFromBeats(beatsMs: LongArray): Float {
        if (beatsMs.size < 4) return 120f
        val gaps = ArrayList<Long>(beatsMs.size - 1)
        for (i in 1 until beatsMs.size) {
            val g = beatsMs[i] - beatsMs[i - 1]
            if (g in 250L..2000L) gaps.add(g)
        }
        if (gaps.isEmpty()) return 120f
        gaps.sort()
        val medianMs = gaps[gaps.size / 2].toFloat()
        return (60_000f / medianMs).coerceIn(50f, 200f)
    }

    companion object {
        /**
         * Computes deterministic 0..1 phase aligned with the active beat of the playing song.
         * Uses exact Spotify beat timestamps when available, or locks to `songPosMs` with `bpm`.
         */
        fun computeBeatPhase(
            songPosMs: Long,
            beatData: TrackBeatData,
            halfTime: Boolean = false,
        ): Float {
            val pos = songPosMs.coerceAtLeast(0L)
            val beats = beatData.beatStartsMs
            if (beats.size >= 4) {
                val step = if (halfTime) 2 else 1
                var idx = beats.binarySearch(pos)
                if (idx < 0) idx = (-idx - 1) - 1
                val alignedIdx = (idx - (idx.coerceAtLeast(0) % step)).coerceIn(0, beats.lastIndex)
                val startMs = beats[alignedIdx]
                val nextIdx = (alignedIdx + step).coerceAtMost(beats.lastIndex)
                val endMs = if (nextIdx > alignedIdx) {
                    beats[nextIdx]
                } else {
                    startMs + ((60_000f / beatData.bpm.coerceIn(45f, 220f)) * step).toLong()
                }
                val span = (endMs - startMs).coerceAtLeast(180L).toFloat()
                return ((pos - startMs).toFloat() / span).coerceIn(0f, 0.999f)
            }

            val effectiveBpm = if (halfTime) {
                (beatData.bpm * 0.5f).coerceIn(38f, 120f)
            } else {
                beatData.bpm.coerceIn(50f, 210f)
            }
            val periodMs = 60_000.0 / effectiveBpm.toDouble()
            val mod = (pos.toDouble() % periodMs) / periodMs
            return abs(mod).toFloat().coerceIn(0f, 0.999f)
        }
    }
}
