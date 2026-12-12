package com.kdresdell.iptvtv.phone

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

// JP's voice, the same voice as on the OMT site. The moment a question goes
// out, a short "Laisse-moi vérifier" (recorded once in his voice, res/raw);
// then his answer, streamed by the server, plays right after it.
// Same file in the other app (app/ and android-app/), keep them in step.

private val FR_CLIPS = listOf(R.raw.jp_check_fr_1, R.raw.jp_check_fr_2, R.raw.jp_check_fr_3)
private val EN_CLIPS = listOf(R.raw.jp_check_en_1, R.raw.jp_check_en_2, R.raw.jp_check_en_3)

private val FR_WORDS = ("le la les un une des et est pas je tu il elle on nous vous ils que qui pour sur dans avec " +
    "ce ça mais ou c'est j'ai au aux du ta ton tes mon ma mes oui non ce soir quel quelle quoi joue chaîne film " +
    "peux-tu est-ce").split(" ").toSet()
private val EN_WORDS = ("the a an and is are not you he she it we they that which for in with this but or to of " +
    "at be have has your my yes no tonight what where when who playing channel movie can does do").split(" ").toSet()

/** True when the question is in English; French otherwise (the family speaks French). */
fun jpSpeaksEnglish(question: String): Boolean {
    val low = question.lowercase()
    val words = Regex("[a-zà-ÿ'-]+").findAll(low).map { it.value }.toList()
    val fr = words.count { it in FR_WORDS } + 2 * low.count { it in "éèêàçùâîôû" }
    val en = words.count { it in EN_WORDS }
    return en > fr
}

class JpVoice(context: Context) {
    private val packageName = context.packageName
    private val player = ExoPlayer.Builder(context.applicationContext).build().apply {
        // An assistant speaking. No audio focus: nothing else plays on the Search
        // screen (and ExoPlayer only handles focus for media and games).
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_ASSISTANT).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
            false
        )
    }

    /** "Laisse-moi vérifier...", in the question's language, right away. */
    fun checking(question: String) {
        val clip = (if (jpSpeaksEnglish(question)) EN_CLIPS else FR_CLIPS).random()
        player.setMediaItem(MediaItem.fromUri("android.resource://$packageName/$clip"))
        player.prepare()
        player.play()
    }

    /** His answer: after the "let me check" if that's still playing, otherwise now. */
    fun say(url: String?) {
        if (url.isNullOrBlank()) return
        val answer = MediaItem.fromUri(url)
        val busy = player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (busy) {
            player.addMediaItem(answer)
        } else {
            player.setMediaItem(answer)
            player.prepare()
            player.play()
        }
    }

    /** Quiet: a new question, leaving Search, or the app going to the background. */
    fun stop() {
        player.stop()
        player.clearMediaItems()
    }

    fun release() = player.release()
}

/** One JpVoice for the screen, quiet when the app goes to the background, freed when the screen goes. */
@Composable
fun rememberJpVoice(): JpVoice {
    val context = LocalContext.current
    val voice = remember { JpVoice(context) }
    DisposableEffect(voice) {
        val lifecycle = (context as? androidx.activity.ComponentActivity)?.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) voice.stop() }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            voice.release()
        }
    }
    return voice
}
