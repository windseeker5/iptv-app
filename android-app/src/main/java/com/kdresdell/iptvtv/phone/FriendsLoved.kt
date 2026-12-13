package com.kdresdell.iptvtv.phone

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// "Loved it" and "Loved by friends" (TV 0.32, phone 0.21).
//
// A heart button (TV: movie and series pages; phone: the movie player and
// the series' episode page). The first press asks
// the name friends will see, once. Each press goes to OMT with the IPTV login
// this app already plays with (same door as Ask JP: no account, no setup).
// OMT keeps only what people press, never what they watch or finish.
//
// Discover then shows "Loved by friends" first: what everyone loved, this
// TV's own picks too (Ken: "I loved it and I don't see it"), newest first,
// found in THIS device's catalog (by TMDB id, else by title + year),
// since a friend may have another provider that spells titles differently.
//
// Same file in the other app (app/ and android-app/), keep them in step.

private const val OMT = "https://omt.dresdell.com"

/** A title a friend loved, as OMT sends it: kind is movie or series. */
data class FriendPick(val kind: String, val title: String, val year: Int, val tmdb: Int, val names: List<String>)

/** A FriendPick found in this catalog. Exactly one of movie / series is set. */
data class FriendMatch(val pick: FriendPick, val movie: VodStream? = null, val series: SeriesShow? = null)

object FriendsLoved {
    const val MOVIE = "movie"
    const val SERIES = "series"

    // The friends list is fetched again when Discover opens, at most this often.
    private const val FRIENDS_MAX_AGE_MS = 5L * 60 * 1000

    private var prefs: SharedPreferences? = null
    private var db: CatalogDatabase? = null
    private var catalogSyncedAt: () -> Long = { 0L }

    /** Goes up when Discover's row should be read again (a love, a new friends list). */
    var version by mutableStateOf(0)
        private set
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    /** The name friends see ("" until the first Loved it). */
    var name by mutableStateOf("")
        private set

    /** Keys (see key()) of what this login loved, so the buttons show it at once. */
    var mine by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What everyone loved, this login too, newest first (cached, so Discover shows it before the network answers). */
    var friends by mutableStateOf<List<FriendPick>>(emptyList())
        private set

    private var friendsFetchedAt = 0L

    // The last match of the picks to this catalog: (pick key, kind, id), and
    // what it was made from (see rematchIfNeeded).
    private var matched: List<Triple<String, String, Int>> = emptyList()
    private var matchedStamp = ""
    private val matchLock = Mutex()

    fun init(context: Context, catalog: CatalogDatabase, syncPrefs: SyncPrefs) = synchronized(this) {
        db = catalog
        catalogSyncedAt = { syncPrefs.catalogSyncedAt() ?: 0L }
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("friends_loved", Context.MODE_PRIVATE)
        prefs = p
        name = p.getString("name", "").orEmpty()
        mine = p.getStringSet("mine", emptySet()).orEmpty().toSet()
        friends = runCatching { parsePicks(JSONArray(p.getString("friends", "[]"))) }.getOrDefault(emptyList())
        matchedStamp = p.getString("matched_stamp", "").orEmpty()
        matched = runCatching {
            val a = JSONArray(p.getString("matched", "[]"))
            (0 until a.length()).map { i -> a.getJSONArray(i).let { Triple(it.getString(0), it.getString(1), it.getInt(2)) } }
        }.getOrDefault(emptyList())
    }

    // "movie|dune part two|2024": the provider's prefix and tags don't
    // count, so the EN, FR, NF or DE copy of a title is the same pick.
    fun key(kind: String, title: String, year: Int = releaseYearFromName(title)): String =
        "$kind|${titleKey(title)}|$year"

    // WhatsLists.titleKey only knows EN / FR / QC (it must match OMT's
    // whats.py), but providers prefix much more: "NF - House of Guinness",
    // "NF-DO - ...", "DE - ...". Any short code before " - " goes first.
    // Same rule as pick_title in OMT's loved.py.
    private val ANY_PREFIX = Regex("^[A-Z0-9]{2,5}(?:-[A-Z0-9]{2,5})?\\s+[-|]\\s+")
    fun titleKey(title: String): String = WhatsLists.titleKey(ANY_PREFIX.replace(title, ""))

    fun isLoved(kind: String, title: String): Boolean = key(kind, title) in mine

    /**
     * Who loved this title, for the movie and series pages ("" = nobody but
     * maybe you: the filled heart already says that). This TV shows as
     * "you": "Jerome", "you, Jerome", "you + 2".
     */
    fun lovedBy(kind: String, title: String, tmdb: Int): String {
        val titleKey = titleKey(title)
        val year = releaseYearFromName(title)
        val names = friends.filter {
            it.kind == kind && ((tmdb > 0 && it.tmdb == tmdb) ||
                (titleKey(it.title) == titleKey && (it.year == year || it.year == 0 || year == 0)))
        }.flatMap { it.names }.distinct()
        val others = names.filter { it != name }
        if (others.isEmpty()) return ""
        return namesLabel(if (isLoved(kind, title)) listOf("you") + others else others)
    }

    fun namesLabel(names: List<String>): String = when (names.size) {
        0 -> ""
        1, 2 -> names.joinToString(", ")
        else -> "${names[0]} + ${names.size - 1}"
    }

    /** Thrown with a short message the page can show as is. */
    class LovedException(message: String) : Exception(message)

    /**
     * Loves (or un-loves) a title on OMT, with [newName] when it was just asked.
     * The button changes right away and goes back if OMT says no.
     */
    suspend fun setLoved(
        login: ProviderCredentials,
        kind: String,
        title: String,
        tmdb: Int,
        loved: Boolean,
        newName: String? = null
    ) {
        val k = key(kind, title)
        val before = mine
        mine = if (loved) mine + k else mine - k
        newName?.let { name = it }
        try {
            val body = post(
                "/api/app/loved", login,
                JSONObject()
                    .put("name", name)
                    .put("kind", kind)
                    .put("title", title)
                    .put("year", releaseYearFromName(title))
                    .put("tmdb", tmdb)
                    .put("loved", loved)
            )
            // An admin may have fixed the name on OMT: keep theirs.
            body.optString("name").takeIf { it.isNotBlank() }?.let { name = it }
            save()
        } catch (e: Exception) {
            mine = before
            if (newName != null) name = prefs?.getString("name", "").orEmpty()
            Log.i(TAG, "Loved it failed: ${e.javaClass.simpleName}: ${e.message}")
            throw LovedException(
                (e as? LovedException)?.message ?: "Could not reach the server. Try again in a moment."
            )
        }
        // Your own pick shows in Discover right away (best effort: the love
        // itself is already saved).
        runCatching {
            refreshIfStale(login, force = true)
            rematchIfNeeded()
        }
        version++
    }

    /** Fetches the friends list when it's older than a few minutes. True when it changed. */
    suspend fun refreshIfStale(login: ProviderCredentials, force: Boolean = false): Boolean {
        if (!login.isComplete || (!force && System.currentTimeMillis() - friendsFetchedAt < FRIENDS_MAX_AGE_MS)) return false
        return try {
            val body = post("/api/app/friends", login, JSONObject())
            friendsFetchedAt = System.currentTimeMillis()
            val newFriends = parsePicks(body.optJSONArray("friends") ?: JSONArray())
            val mineArray = body.optJSONArray("mine") ?: JSONArray()
            val newMine = (0 until mineArray.length()).mapNotNull { i ->
                mineArray.optJSONObject(i)?.let { o -> key(o.optString("kind"), o.optString("title"), o.optInt("year")) }
            }.toSet()
            val changed = newFriends != friends
            friends = newFriends
            mine = newMine
            body.optString("name").takeIf { it.isNotBlank() }?.let { name = it }
            save()
            // New names on a title already shown: Discover reads them again.
            if (changed) version++
            changed
        } catch (e: Exception) {
            Log.i(TAG, "Friends list failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    /** Discover's row: the picks found in this catalog, from the last match (fast: id lookups only). */
    fun matches(): List<FriendMatch> {
        val db = db ?: return emptyList()
        val byKey = friends.associateBy { key(it.kind, it.title, it.year) }
        // Several picks can be the same show here: a friend loved the "NF-DO"
        // copy, another a copy with no year, a third the "EN" one, each found
        // on a different row of this catalog. One poster per show (same
        // title and year as this catalog spells it), with all their names,
        // the newest pick's copy first. Two posters with the same id would
        // also crash the row (LazyRow keys).
        val merged = LinkedHashMap<String, FriendMatch>()
        for ((pickKey, kind, id) in matched) {
            val pick = byKey[pickKey] ?: continue
            val hit = when (val found = db.findById(kind, id)) {
                is SearchResult.Vod -> FriendMatch(pick, movie = found.movie)
                is SearchResult.Series -> FriendMatch(pick, series = found.series)
                else -> null
            } ?: continue
            val show = key(kind, hit.movie?.name ?: hit.series!!.name)
            merged[show] = merged[show]?.let { it.copy(pick = it.pick.copy(names = (it.pick.names + pick.names).distinct())) } ?: hit
        }
        return merged.values.toList()
    }

    /**
     * Finds the friends' picks in this catalog again when the list or the
     * catalog changed since last time. It searches the whole catalog
     * (150,000 titles here), too slow to do while Discover opens on a
     * Chromecast, so it runs in the background and its result is kept.
     * True when the result changed.
     */
    suspend fun rematchIfNeeded(): Boolean = matchLock.withLock {
        val db = db ?: return false
        withContext(Dispatchers.IO) {
            val stamp = "${friends.hashCode()}:${catalogSyncedAt()}"
            if (stamp == matchedStamp) return@withContext false
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val startedAt = System.currentTimeMillis()
                val result = scan(db, friends)
                Log.i(TAG, "Loved by friends: ${result.size} of ${friends.size} found in this catalog (${System.currentTimeMillis() - startedAt} ms)")
                val changed = result != matched
                matched = result
                matchedStamp = stamp
                save()
                if (changed) withContext(Dispatchers.Main) { version++ }
                changed
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            }
        }
    }

    // Finds each pick in this catalog: TMDB id first, else title + year (one
    // year either way, as release years differ between countries), else title
    // alone when one side has no year. A title the provider has more than once
    // (EN / FR / 4K) shows once: the copy spelled like the friend's, else one
    // in the same language, else the first. Returns (pick key, kind, id) in
    // pick order.
    private fun scan(db: CatalogDatabase, picks: List<FriendPick>): List<Triple<String, String, Int>> {
        if (picks.isEmpty()) return emptyList()
        val found = HashMap<FriendPick, Pair<Int, Int>>() // pick -> (catalog id, score)
        for ((kind, table) in listOf(MOVIE to "movie", SERIES to "tv")) {
            val ofKind = picks.filter { it.kind == kind }
            if (ofKind.isEmpty()) continue
            val byTmdb = ofKind.filter { it.tmdb > 0 }.groupBy { it.tmdb }
            val byTitle = ofKind.groupBy { titleKey(it.title) }
            // The longest word of each title is enough to find every copy of it.
            val words = byTitle.keys.mapNotNull { k -> k.split(' ').maxByOrNull { it.length }?.takeIf { it.isNotEmpty() } }.toSet()
            db.forEachCatalogRowLike(table, byTmdb.keys, words) { id, rowName, tmdb ->
                val titleKey = titleKey(rowName)
                val year = releaseYearFromName(rowName)
                val candidates = (if (tmdb > 0) byTmdb[tmdb].orEmpty() else emptyList()) +
                    byTitle[titleKey].orEmpty().filter { p ->
                        p.year == 0 || year == 0 || kotlin.math.abs(p.year - year) <= 1
                    }
                for (pick in candidates.distinct()) {
                    val score = when {
                        rowName == pick.title -> 3
                        rowName.take(2).equals(pick.title.take(2), ignoreCase = true) -> 2
                        else -> 1
                    }
                    val best = found[pick]
                    if (best == null || score > best.second) found[pick] = id to score
                }
            }
        }
        return picks.mapNotNull { pick ->
            val id = found[pick]?.first ?: return@mapNotNull null
            Triple(key(pick.kind, pick.title, pick.year), pick.kind, id)
        }
    }

    private suspend fun post(path: String, login: ProviderCredentials, payload: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            payload.put("username", login.username).put("password", login.password)
            val request = Request.Builder().url("$OMT$path")
                .post(payload.toString().toRequestBody(json))
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val message = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                    throw LovedException(message ?: "Server said HTTP ${response.code}")
                }
                JSONObject(text)
            }
        }

    private const val TAG = "KdFriends"

    private fun parsePicks(array: JSONArray): List<FriendPick> = (0 until array.length()).mapNotNull { i ->
        val o = array.optJSONObject(i) ?: return@mapNotNull null
        val kind = o.optString("kind")
        if (kind != MOVIE && kind != SERIES) return@mapNotNull null
        val names = o.optJSONArray("names")
        FriendPick(
            kind = kind,
            title = o.optString("title"),
            year = o.optInt("year"),
            tmdb = o.optInt("tmdb"),
            names = (0 until (names?.length() ?: 0)).map { names!!.optString(it) }.filter { it.isNotBlank() }
        )
    }

    private fun save() {
        val array = JSONArray()
        for (p in friends) {
            array.put(
                JSONObject().put("kind", p.kind).put("title", p.title).put("year", p.year)
                    .put("tmdb", p.tmdb).put("names", JSONArray(p.names))
            )
        }
        val matchedArray = JSONArray()
        for ((k, kind, id) in matched) matchedArray.put(JSONArray().put(k).put(kind).put(id))
        prefs?.edit()
            ?.putString("matched", matchedArray.toString())
            ?.putString("matched_stamp", matchedStamp)
            ?.putString("name", name)
            ?.putStringSet("mine", mine)
            ?.putString("friends", array.toString())
            ?.apply()
    }
}
