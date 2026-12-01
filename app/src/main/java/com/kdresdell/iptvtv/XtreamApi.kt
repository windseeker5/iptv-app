package com.kdresdell.iptvtv

import android.os.Process
import android.util.JsonReader
import android.util.JsonToken
import android.util.Xml
import java.io.InputStream
import java.net.URLEncoder
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

data class LiveCategory(val categoryId: String, val categoryName: String)
data class LiveChannel(
    val streamId: Int,
    val name: String,
    val categoryId: String,
    val streamIcon: String = ""
)

data class VodCategory(val categoryId: String, val categoryName: String)
data class VodStream(
    val streamId: Int,
    val name: String,
    val categoryId: String,
    val streamIcon: String = "",
    val containerExtension: String = "mp4",
    // What's New only. releaseYear is parsed from the "(2026)" the provider
    // puts in the name (0 = none); tmdb is the provider's TMDB id, the key
    // for the IMDb scores (see LiveChannelDatabase.imdb_ratings); imdbRating
    // is only filled by the What's New queries (0 = unknown). The provider's
    // own rating is deliberately not used.
    val releaseYear: Int = 0,
    val tmdb: Int = 0,
    val imdbRating: Double = 0.0
)

// Xtream treats series (TV shows) as a third content type, separate from
// VOD movies - a series has no direct stream_id of its own, only episodes
// (fetched via getSeriesEpisodes), each with its own playable id.
data class SeriesShow(
    val seriesId: Int,
    val name: String,
    val categoryId: String,
    val cover: String = "",
    // See VodStream.
    val releaseYear: Int = 0,
    val tmdb: Int = 0,
    val imdbRating: Double = 0.0
)

private val YEAR_IN_NAME = Regex("\\((?:19|20)\\d\\d\\)")

// The provider puts the release year in the title, "EN - Moana (2026)".
internal fun releaseYearFromName(name: String): Int =
    YEAR_IN_NAME.find(name)?.value?.substring(1, 5)?.toIntOrNull() ?: 0

data class SeriesEpisode(
    val episodeId: Int,
    val episodeNum: Int,
    val season: Int,
    val title: String,
    val containerExtension: String = "mp4",
    val description: String = ""
)

// get_series_info's root-level "info" plot (the show's own synopsis) and
// rating, plus its episodes - kept together since all three come from the
// same call and the episode picker (§6.6) shows them together.
data class SeriesDetails(
    val description: String,
    val rating: String,
    val episodes: List<SeriesEpisode>
)

// get_vod_info's plot + rating for a movie - same idea as SeriesDetails,
// one call covers both. The rest feeds the movie page (MovieDetailsScreen,
// 0.25); every field is blank when the provider doesn't send it, and the
// page simply leaves that part out - nothing is ever made up.
data class VodDetails(
    val description: String,
    val rating: String,
    val genre: String = "",
    // Already formatted for display, e.g. "1 h 52 min".
    val duration: String = "",
    val releaseYear: String = "",
    val director: String = "",
    val cast: String = "",
    val backdrop: String = "",
    // YouTube video id (the provider sends either the id or a full link).
    val trailer: String = ""
)

private val YOUTUBE_ID = Regex("(?:v=|youtu\\.be/|embed/|shorts/)([A-Za-z0-9_-]{11})")

// "dQw4w9WgXcQ", "https://www.youtube.com/watch?v=dQw4w9WgXcQ" and
// "https://youtu.be/dQw4w9WgXcQ" all give the id; anything else gives "".
internal fun youtubeIdFrom(raw: String): String {
    val value = raw.trim()
    if (Regex("[A-Za-z0-9_-]{11}").matches(value)) return value
    return YOUTUBE_ID.find(value)?.groupValues?.get(1) ?: ""
}

// "01:52:30" or 6750 seconds -> "1 h 52 min"; "" when unknown.
// The "hh:mm:ss" text wins: on this provider duration_secs is sometimes
// the length in MINUTES (Inception 4K-FR: "02:28:08" but secs=148, which
// showed as "2 min"), while the text was right on every title checked.
internal fun formatDuration(hms: String, seconds: Long): String {
    val parts = hms.trim().split(":").mapNotNull { it.toLongOrNull() }
    val fromText = if (parts.size == 3) parts[0] * 3600 + parts[1] * 60 + parts[2] else 0L
    val total = fromText.takeIf { it > 0 } ?: seconds
    if (total < 60) return ""
    val h = total / 3600
    val m = (total % 3600) / 60
    return if (h > 0) "$h h ${m.toString().padStart(2, '0')} min" else "$m min"
}

data class NowPlayingInfo(
    val title: String,
    val description: String,
    val startEpochSeconds: Long?,
    val stopEpochSeconds: Long?
)

// A single program in a channel's EPG timeline (My TV guide, STYLE_GUIDE.md
// §6.3) - unlike NowPlayingInfo, both timestamps are required since a
// program with no known start/stop can't be placed or sized on the grid.
data class EpgProgram(
    val title: String,
    val description: String,
    val startEpochSeconds: Long,
    val stopEpochSeconds: Long
)

// Account/subscription info from the bare player_api.php call (no
// "action" param) - Xtream returns this alongside server_info, which this
// app doesn't need. Either field can be absent/blank depending on the
// provider (e.g. a lifetime account has no exp_date) - both are nullable
// rather than defaulted, so callers can tell "unknown" apart from "0".
data class AccountInfo(
    val createdAtEpochSeconds: Long?,
    val expDateEpochSeconds: Long?
)

class XtreamApiException(message: String) : Exception(message)

// Talks to the Xtream Codes player_api.php contract documented in
// docs/xtream-api.md. Auth is plain username/password query params, same
// as every other call to this API - nothing here should ever be logged.
class XtreamApi(private val credentials: ProviderCredentials) {
    private val client = OkHttpClient()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun normalizedBaseUrl(): String {
        val trimmed = credentials.serverUrl.trim().trimEnd('/')
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun playerApiUrl(action: String, extraParams: String = ""): String {
        val base = normalizedBaseUrl()
        val user = encode(credentials.username)
        val pass = encode(credentials.password)
        return "$base/player_api.php?username=$user&password=$pass&action=$action$extraParams"
    }

    private suspend fun getJson(url: String): String = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw XtreamApiException("Server returned HTTP ${response.code}")
                }
                response.body?.string()?.takeIf { it.isNotBlank() }
                    ?: throw XtreamApiException("Empty response from server")
            }
        } catch (e: XtreamApiException) {
            throw e
        } catch (e: Exception) {
            throw XtreamApiException("Could not reach server: ${e.message}")
        }
    }

    // §6.4 subscription progress bar - the bare player_api.php call (no
    // "action" param) returns { "user_info": {...}, "server_info": {...} };
    // only user_info's created_at/exp_date are used here. Returns nulls on
    // any failure - this is a display-only extra, never worth failing
    // sync/search over.
    suspend fun getAccountInfo(): AccountInfo {
        val base = normalizedBaseUrl()
        val user = encode(credentials.username)
        val pass = encode(credentials.password)
        return try {
            val body = getJson("$base/player_api.php?username=$user&password=$pass")
            val userInfo = JSONObject(body).optJSONObject("user_info")
            AccountInfo(
                createdAtEpochSeconds = userInfo?.optString("created_at")?.toLongOrNull(),
                expDateEpochSeconds = userInfo?.optString("exp_date")?.toLongOrNull()
            )
        } catch (e: Exception) {
            AccountInfo(null, null)
        }
    }

    suspend fun getLiveCategories(): List<LiveCategory> {
        val body = getJson(playerApiUrl("get_live_categories"))
        val array = parseArray(body, "Unexpected response listing categories - check server URL/credentials")
        return (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            LiveCategory(
                categoryId = obj.optString("category_id"),
                categoryName = obj.optString("category_name")
            )
        }
    }

    // Pass null to fetch every live channel across all categories (used by search).
    suspend fun getLiveStreams(categoryId: String? = null): List<LiveChannel> {
        val extra = categoryId?.let { "&category_id=${encode(it)}" } ?: ""
        val body = getJson(playerApiUrl("get_live_streams", extra))
        val array = parseArray(body, "Unexpected response listing channels")
        return (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            LiveChannel(
                streamId = obj.optInt("stream_id"),
                name = obj.optString("name"),
                categoryId = obj.optString("category_id"),
                streamIcon = obj.optString("stream_icon")
            )
        }
    }

    // Used to build the local search index. Streams the response body
    // token-by-token straight into SQLite instead of materializing the
    // whole (potentially huge, provider-dependent) catalog as one big
    // JSONArray/List<LiveChannel> in memory - that approach caused real
    // ANRs against a provider with a very large channel count.
    suspend fun syncAllLiveChannelsInto(
        db: LiveChannelDatabase,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(playerApiUrl("get_live_streams")).build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw XtreamApiException("Server returned HTTP ${response.code}")
                }
                val body = response.body ?: throw XtreamApiException("Empty response from server")
                body.charStream().use { reader ->
                    JsonReader(reader).use { json ->
                        val channels = sequence {
                            json.beginArray()
                            while (json.hasNext()) {
                                var streamId = 0
                                var name = ""
                                var categoryId = ""
                                var streamIcon = ""
                                json.beginObject()
                                while (json.hasNext()) {
                                    val fieldName = json.nextName()
                                    if (json.peek() == JsonToken.NULL) {
                                        json.skipValue()
                                        continue
                                    }
                                    when (fieldName) {
                                        "stream_id" -> streamId = json.nextString().toIntOrNull() ?: 0
                                        "name" -> name = json.nextString()
                                        "category_id" -> categoryId = json.nextString()
                                        "stream_icon" -> streamIcon = json.nextString()
                                        else -> json.skipValue()
                                    }
                                }
                                json.endObject()
                                yield(LiveChannel(streamId, name, categoryId, streamIcon))
                            }
                            json.endArray()
                        }
                        db.replaceAll(channels, onProgress)
                    }
                }
            }
        } catch (e: XtreamApiException) {
            throw e
        } catch (e: Exception) {
            throw XtreamApiException("Could not reach server: ${e.message}")
        }
    }

    suspend fun getVodCategories(): List<VodCategory> {
        val body = getJson(playerApiUrl("get_vod_categories"))
        val array = parseArray(body, "Unexpected response listing VOD categories")
        return (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            VodCategory(
                categoryId = obj.optString("category_id"),
                categoryName = obj.optString("category_name")
            )
        }
    }

    // Mirrors syncAllLiveChannelsInto - a real provider's VOD catalog can be
    // just as large as its live one, so this streams into SQLite the same way.
    suspend fun syncAllVodStreamsInto(
        db: LiveChannelDatabase,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(playerApiUrl("get_vod_streams")).build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw XtreamApiException("Server returned HTTP ${response.code}")
                }
                val body = response.body ?: throw XtreamApiException("Empty response from server")
                body.charStream().use { reader ->
                    JsonReader(reader).use { json ->
                        val streams = sequence {
                            json.beginArray()
                            while (json.hasNext()) {
                                var streamId = 0
                                var name = ""
                                var categoryId = ""
                                var streamIcon = ""
                                var containerExtension = "mp4"
                                var tmdb = 0
                                json.beginObject()
                                while (json.hasNext()) {
                                    val fieldName = json.nextName()
                                    if (json.peek() == JsonToken.NULL) {
                                        json.skipValue()
                                        continue
                                    }
                                    when (fieldName) {
                                        "stream_id" -> streamId = json.nextString().toIntOrNull() ?: 0
                                        "name" -> name = json.nextString()
                                        "category_id" -> categoryId = json.nextString()
                                        "stream_icon" -> streamIcon = json.nextString()
                                        "container_extension" -> containerExtension = json.nextString()
                                        "tmdb" -> tmdb = json.nextString().toIntOrNull() ?: 0
                                        else -> json.skipValue()
                                    }
                                }
                                json.endObject()
                                yield(VodStream(streamId, name, categoryId, streamIcon, containerExtension, releaseYearFromName(name), tmdb))
                            }
                            json.endArray()
                        }
                        db.replaceAllVod(streams, onProgress)
                    }
                }
            }
        } catch (e: XtreamApiException) {
            throw e
        } catch (e: Exception) {
            throw XtreamApiException("Could not reach server: ${e.message}")
        }
    }

    // Mirrors syncAllVodStreamsInto for the series catalog. Only the show
    // list is synced/searchable here - episodes are fetched per-series
    // on demand via getSeriesEpisodes, not indexed up front.
    suspend fun syncAllSeriesInto(
        db: LiveChannelDatabase,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(playerApiUrl("get_series")).build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw XtreamApiException("Server returned HTTP ${response.code}")
                }
                val body = response.body ?: throw XtreamApiException("Empty response from server")
                body.charStream().use { reader ->
                    JsonReader(reader).use { json ->
                        val seriesSeq = sequence {
                            json.beginArray()
                            while (json.hasNext()) {
                                var seriesId = 0
                                var name = ""
                                var categoryId = ""
                                var cover = ""
                                var tmdb = 0
                                json.beginObject()
                                while (json.hasNext()) {
                                    val fieldName = json.nextName()
                                    if (json.peek() == JsonToken.NULL) {
                                        json.skipValue()
                                        continue
                                    }
                                    when (fieldName) {
                                        "series_id" -> seriesId = json.nextString().toIntOrNull() ?: 0
                                        "name" -> name = json.nextString()
                                        "category_id" -> categoryId = json.nextString()
                                        "cover" -> cover = json.nextString()
                                        "tmdb" -> tmdb = json.nextString().toIntOrNull() ?: 0
                                        else -> json.skipValue()
                                    }
                                }
                                json.endObject()
                                yield(SeriesShow(seriesId, name, categoryId, cover, releaseYearFromName(name), tmdb))
                            }
                            json.endArray()
                        }
                        db.replaceAllSeries(seriesSeq, onProgress)
                    }
                }
            }
        } catch (e: XtreamApiException) {
            throw e
        } catch (e: Exception) {
            throw XtreamApiException("Could not reach server: ${e.message}")
        }
    }

    // A single series' episodes, grouped by season in the response
    // ("episodes": {"1": [...], "2": [...]}) - small enough per-series to
    // parse as one JSONObject, unlike the full catalogs above.
    suspend fun getSeriesEpisodes(seriesId: Int): SeriesDetails {
        val body = getJson(playerApiUrl("get_series_info", "&series_id=$seriesId"))
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw XtreamApiException("Unexpected response loading episodes")
        }
        val seriesInfo = root.optJSONObject("info")
        val seriesDescription = seriesInfo?.optString("plot")?.takeIf { it.isNotBlank() } ?: ""
        val seriesRating = parseRating(seriesInfo)
        val episodesBySeason = root.optJSONObject("episodes") ?: return SeriesDetails(seriesDescription, seriesRating, emptyList())
        val episodes = mutableListOf<SeriesEpisode>()
        val seasonKeys = episodesBySeason.keys()
        while (seasonKeys.hasNext()) {
            val seasonKey = seasonKeys.next()
            val seasonNumber = seasonKey.toIntOrNull() ?: 0
            val array = episodesBySeason.optJSONArray(seasonKey) ?: continue
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                // Per-episode synopsis lives in a nested "info" object on
                // most providers, occasionally at the top level - check both.
                val info = obj.optJSONObject("info")
                val description = info?.optString("plot")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("plot").takeIf { it.isNotBlank() }
                    ?: ""
                episodes.add(
                    SeriesEpisode(
                        episodeId = obj.optString("id").toIntOrNull() ?: 0,
                        episodeNum = obj.optInt("episode_num"),
                        season = seasonNumber,
                        title = obj.optString("title"),
                        containerExtension = obj.optString("container_extension").ifBlank { "mp4" },
                        description = description
                    )
                )
            }
        }
        return SeriesDetails(seriesDescription, seriesRating, episodes.sortedWith(compareBy({ it.season }, { it.episodeNum })))
    }

    // Provider rating for a movie/series - "rating" is the usual IMDB/TMDB-style
    // score out of 10; some providers only send "rating_5based" (0-5 stars)
    // instead. Never fabricated: blank/zero/missing all fall through to "".
    private fun parseRating(info: JSONObject?): String {
        val outOfTen = info?.optString("rating")?.trim()?.takeIf { it.isNotBlank() && it.toDoubleOrNull()?.let { v -> v > 0 } == true }
        if (outOfTen != null) return "$outOfTen/10"
        val outOfFive = info?.optString("rating_5based")?.trim()?.takeIf { it.isNotBlank() && it.toDoubleOrNull()?.let { v -> v > 0 } == true }
        if (outOfFive != null) return "$outOfFive/5"
        return ""
    }

    // Movie synopsis + rating - not included in get_vod_streams, needs its
    // own call. Only invoked when a movie is actually opened in the player
    // or viewed from My Librairie, never for the whole catalog.
    suspend fun getVodDetails(streamId: Int): VodDetails {
        return try {
            val body = getJson(playerApiUrl("get_vod_info", "&vod_id=$streamId"))
            val info = JSONObject(body).optJSONObject("info")
            fun text(vararg keys: String): String =
                keys.firstNotNullOfOrNull { k -> info?.optString(k)?.trim()?.takeIf { it.isNotBlank() && it != "null" } } ?: ""
            val backdrop = info?.optJSONArray("backdrop_path")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.firstOrNull { it.startsWith("http") }
            } ?: text("backdrop_path").takeIf { it.startsWith("http") } ?: ""
            VodDetails(
                description = text("plot", "description"),
                rating = parseRating(info),
                genre = text("genre"),
                duration = formatDuration(text("duration"), info?.optLong("duration_secs") ?: 0L),
                releaseYear = text("releasedate", "release_date", "year").take(4).takeIf { it.all(Char::isDigit) && it.length == 4 } ?: "",
                director = text("director"),
                cast = text("cast", "actors"),
                backdrop = backdrop,
                trailer = youtubeIdFrom(text("youtube_trailer", "trailer"))
            )
        } catch (e: Exception) {
            VodDetails("", "")
        }
    }

    // Every player_api.php EPG endpoint (get_short_epg, get_simple_data_table)
    // returns times shifted +2h on this provider - verified 2026-09-18
    // against real schedules and against TiViMate, which reads xmltv.php
    // instead. xmltv.php is the only correct source: every time carries an
    // explicit UTC offset ("20260918235900 +0200"), so nothing is guessed.
    //
    // It is one ~74MB file (~13MB gzipped, no ETag) covering every channel,
    // so it must only ever run in the background (see EpgSync) and be
    // filtered while streaming - never held whole in memory.
    //
    // Xtream links a channel to its guide entries through epg_channel_id,
    // which get_live_streams returns per channel. Asked per category, that
    // stays a small response (unlike the whole catalog).
    suspend fun getEpgChannelIds(categoryId: String): Map<Int, String> {
        val body = getJson(playerApiUrl("get_live_streams", "&category_id=${encode(categoryId)}"))
        val array = parseArray(body, "Unexpected response listing channels")
        val ids = HashMap<Int, String>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val epgId = obj.optString("epg_channel_id")
            if (epgId.isNotBlank() && epgId != "null") ids[obj.optInt("stream_id")] = epgId
        }
        return ids
    }

    // Streams xmltv.php through a pull parser and keeps only the programmes
    // of the wanted epg_channel_ids, so memory stays proportional to what
    // the app shows, not to the provider's whole guide. Runs at background
    // thread priority so it can't steal CPU from video decoding on this
    // TV's weak SoC. Throws on any failure: a half-parsed file would look
    // like "these channels have no guide" and must not overwrite the cache.
    suspend fun fetchXmltvPrograms(wantedEpgIds: Set<String>): Map<String, List<EpgProgram>> =
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            val previousPriority = Process.getThreadPriority(Process.myTid())
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val request = Request.Builder().url("${normalizedBaseUrl()}/xmltv.php?username=${encode(credentials.username)}&password=${encode(credentials.password)}").build()
                // The server can go quiet for a while while it builds the
                // file - the default 10s read timeout would kill it.
                val xmltvClient = client.newBuilder().readTimeout(2, TimeUnit.MINUTES).build()
                xmltvClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw XtreamApiException("Server returned HTTP ${response.code}")
                    }
                    val body = response.body ?: throw XtreamApiException("Empty response from server")
                    parseXmltv(body.byteStream(), wantedEpgIds) { context.ensureActive() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: XtreamApiException) {
                throw e
            } catch (e: Exception) {
                throw XtreamApiException("Could not load guide: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                Process.setThreadPriority(previousPriority)
            }
        }

    private fun parseXmltv(
        input: InputStream,
        wantedEpgIds: Set<String>,
        checkCancelled: () -> Unit
    ): Map<String, List<EpgProgram>> {
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        val timeFormat = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val programs = HashMap<String, MutableList<EpgProgram>>()
        var seen = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "programme") {
                if ((++seen and 0x3FF) == 0) checkCancelled()
                val channel = parser.getAttributeValue(null, "channel")
                if (channel != null && channel in wantedEpgIds) {
                    val start = parseXmltvTime(parser.getAttributeValue(null, "start"), timeFormat)
                    val stop = parseXmltvTime(parser.getAttributeValue(null, "stop"), timeFormat)
                    var title = ""
                    var description = ""
                    val depth = parser.depth
                    while (true) {
                        val inner = parser.next()
                        if (inner == XmlPullParser.END_DOCUMENT) break
                        if (inner == XmlPullParser.END_TAG && parser.depth == depth) break
                        if (inner == XmlPullParser.START_TAG) {
                            when (parser.name) {
                                "title" -> parser.nextText().let { if (title.isEmpty()) title = it }
                                "desc" -> parser.nextText().let { if (description.isEmpty()) description = it }
                            }
                        }
                    }
                    // Same rule as before: a program that can't be timed or
                    // named can't be placed on the grid.
                    if (start != null && stop != null && title.isNotBlank()) {
                        programs.getOrPut(channel) { mutableListOf() }.add(EpgProgram(title, description, start, stop))
                    }
                }
            }
            event = parser.next()
        }
        return programs.mapValues { (_, list) -> list.sortedBy { it.startEpochSeconds } }
    }

    // "20260918235900 +0200" -> epoch seconds. A time with no offset is UTC
    // per the XMLTV spec.
    private fun parseXmltvTime(value: String?, format: SimpleDateFormat): Long? {
        if (value.isNullOrBlank()) return null
        val withOffset = if (value.contains(' ')) value else "$value +0000"
        return try {
            format.parse(withOffset)?.time?.div(1000)
        } catch (e: ParseException) {
            null
        }
    }

    companion object {
        fun currentAndNextFrom(
            programs: List<EpgProgram>,
            nowEpochSeconds: Long = System.currentTimeMillis() / 1000
        ): Pair<EpgProgram?, EpgProgram?> {
            val currentIndex = programs.indexOfFirst { nowEpochSeconds < it.stopEpochSeconds }
            if (currentIndex == -1) return null to null
            val current = programs[currentIndex]
            val isCurrentlyAiring = nowEpochSeconds >= current.startEpochSeconds
            val next = programs.getOrNull(currentIndex + 1)
            return if (isCurrentlyAiring) current to next else null to current
        }
    }

    // {server}/live/{username}/{password}/{stream_id}.ts - path-based, no API call needed.
    fun liveStreamUrl(streamId: Int): String {
        val base = normalizedBaseUrl()
        val user = encode(credentials.username)
        val pass = encode(credentials.password)
        return "$base/live/$user/$pass/$streamId.ts"
    }

    // {server}/movie/{username}/{password}/{stream_id}.{container_extension} - path-based, no API call needed.
    fun vodStreamUrl(streamId: Int, containerExtension: String): String {
        val base = normalizedBaseUrl()
        val user = encode(credentials.username)
        val pass = encode(credentials.password)
        val ext = containerExtension.ifBlank { "mp4" }
        return "$base/movie/$user/$pass/$streamId.$ext"
    }

    // {server}/series/{username}/{password}/{episode_id}.{container_extension} - path-based, no API call needed.
    fun seriesEpisodeUrl(episodeId: Int, containerExtension: String): String {
        val base = normalizedBaseUrl()
        val user = encode(credentials.username)
        val pass = encode(credentials.password)
        val ext = containerExtension.ifBlank { "mp4" }
        return "$base/series/$user/$pass/$episodeId.$ext"
    }

    private fun parseArray(body: String, errorMessage: String): JSONArray =
        try {
            JSONArray(body)
        } catch (e: Exception) {
            throw XtreamApiException(errorMessage)
        }
}
