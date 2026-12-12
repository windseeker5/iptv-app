package com.kdresdell.iptvtv.phone

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

// Ask JP (the OMT site's helper) from Search: a search that starts with "JP"
// goes to JP instead of the local search. This phone is connected to someone's
// OMT account once, with a code typed on omt.dresdell.com/pair (Settings > JP);
// the key it gets back is kept in this device's preferences only.
// Same file in the TV app (app/), keep them in step.

private const val OMT = "https://omt.dresdell.com"

/** A channel, movie or series JP's answer points to: kind is live, movie or series. */
data class JpItem(val kind: String, val id: Int, val name: String)

data class JpAnswer(val reply: String, val items: List<JpItem>)

data class JpPairing(val code: String, val poll: String, val url: String, val expiresInSeconds: Int)

sealed class JpPairStatus {
    object Waiting : JpPairStatus()
    data class Connected(val name: String) : JpPairStatus()
    object Expired : JpPairStatus()
}

class JpNotConnectedException : Exception("This phone isn't connected to JP")

object JpTrigger {
    // "JP" as the first word, the way people say or type it, and the way voice
    // typing writes it down: "JP", "J.P.", "J-P", "GP", "Jay Pee", "Jipé"...
    // An optional "hey" / "ok" / "dis" first. Only at the very start, so a title
    // that merely contains JP still searches normally.
    private val PATTERN = Regex(
        "^\\s*(?:(?:hey|hé|he|ok|okay|dis|salut|allo|allô|yo)[\\s,]+)?" +
            "(?:[jg]\\.?\\s*-?\\s*p\\.?|jay\\s*-?\\s*(?:p|pee|pi)\\.?|ji\\s*-?\\s*p[eéi]|[jg]ip[eéi]|chipé)" +
            "(?=[\\s,:;.!?]|$)[\\s,:;.!?-]*(.*)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    /** The question after "JP" (maybe empty: just "JP" so far), or null when it's a normal search. */
    fun question(text: String): String? = PATTERN.matchEntire(text)?.groupValues?.get(1)?.trim()
}

class JpClient(context: Context) {
    private val prefs = context.getSharedPreferences("jp_link", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // JP can think for a while (the server gives up at 3 minutes).
        .readTimeout(200, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    /** Whose OMT account this device asks JP as, or null when not connected. */
    val connectedName: String?
        get() = prefs.getString(KEY_NAME, null)?.takeIf { prefs.getString(KEY_KEY, null) != null }

    fun disconnect() {
        prefs.edit().remove(KEY_KEY).remove(KEY_NAME).apply()
    }

    suspend fun startPairing(device: String): JpPairing = withContext(Dispatchers.IO) {
        val body = post("/api/app/pair", JSONObject().put("device", device), key = null)
        JpPairing(
            code = body.getString("code"),
            poll = body.getString("poll"),
            url = body.optString("url", "omt.dresdell.com/pair"),
            expiresInSeconds = body.optInt("expires_in", 600)
        )
    }

    suspend fun pollPairing(poll: String): JpPairStatus = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$OMT/api/app/pair/poll")
            .post(JSONObject().put("poll", poll).toString().toRequestBody(json)).build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext JpPairStatus.Expired
            if (!response.isSuccessful) throw XtreamApiException("JP: HTTP ${response.code}")
            val body = JSONObject(response.body?.string().orEmpty())
            if (body.optString("status") != "ok") return@withContext JpPairStatus.Waiting
            val name = body.optString("name").ifBlank { "you" }
            prefs.edit().putString(KEY_KEY, body.getString("key")).putString(KEY_NAME, name).apply()
            JpPairStatus.Connected(name)
        }
    }

    suspend fun ask(question: String): JpAnswer = withContext(Dispatchers.IO) {
        val key = prefs.getString(KEY_KEY, null) ?: throw JpNotConnectedException()
        val body = post("/api/app/ask", JSONObject().put("message", question), key)
        val items = body.optJSONArray("items")
        JpAnswer(
            reply = body.optString("reply"),
            items = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                val item = items!!.getJSONObject(i)
                val kind = item.optString("kind")
                val id = item.optInt("id")
                if (kind in setOf("live", "movie", "series") && id > 0) JpItem(kind, id, item.optString("name")) else null
            }
        )
    }

    private fun post(path: String, payload: JSONObject, key: String?): JSONObject {
        val request = Request.Builder().url("$OMT$path")
            .post(payload.toString().toRequestBody(json))
            .apply { if (key != null) header("Authorization", "Bearer $key") }
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 401 && key != null) {
                disconnect() // disconnected on the site (profile page): connect again
                throw JpNotConnectedException()
            }
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                throw XtreamApiException(message ?: "JP: HTTP ${response.code}")
            }
            return JSONObject(text)
        }
    }

    private companion object {
        const val KEY_KEY = "app_key"
        const val KEY_NAME = "name"
    }
}
