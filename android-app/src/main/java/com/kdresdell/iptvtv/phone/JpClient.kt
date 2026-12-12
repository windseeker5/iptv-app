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
// goes to JP instead of the local search. Nothing to set up: the question
// goes with the IPTV login this app already plays with, and the server only
// answers when the IPTV provider says that login is an active subscription.
// Same file in the other app (app/ and android-app/), keep them in step.

private const val OMT = "https://omt.dresdell.com"

/** A channel, movie or series JP's answer points to: kind is live, movie or series. */
data class JpItem(val kind: String, val id: Int, val name: String)

/** voiceUrl: his spoken answer (an MP3 streamed as it's made), or null when the voice is off. */
data class JpAnswer(val reply: String, val items: List<JpItem>, val voiceUrl: String? = null)

/** The IPTV provider turned this login down (wrong, or the subscription ran out). */
class JpNotAllowedException : Exception("JP only answers apps with an active IPTV subscription.")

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
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // JP can think for a while (the server gives up at 3 minutes).
        .readTimeout(200, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    init {
        // 0.27 / 0.16 connected with a code and kept a key here: not used any more.
        context.deleteSharedPreferences("jp_link")
    }

    suspend fun ask(question: String, login: ProviderCredentials): JpAnswer = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("message", question)
            .put("username", login.username)
            .put("password", login.password)
        val request = Request.Builder().url("$OMT/api/app/ask")
            .post(payload.toString().toRequestBody(json))
            .build()
        val body = client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 401) throw JpNotAllowedException()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                throw XtreamApiException(message ?: "JP: HTTP ${response.code}")
            }
            JSONObject(text)
        }
        val items = body.optJSONArray("items")
        JpAnswer(
            reply = body.optString("reply"),
            items = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                val item = items!!.getJSONObject(i)
                val kind = item.optString("kind")
                val id = item.optInt("id")
                if (kind in setOf("live", "movie", "series") && id > 0) JpItem(kind, id, item.optString("name")) else null
            },
            voiceUrl = body.optString("voice").takeIf { !body.isNull("voice") && it.startsWith("/") }?.let { "$OMT$it" }
        )
    }
}
