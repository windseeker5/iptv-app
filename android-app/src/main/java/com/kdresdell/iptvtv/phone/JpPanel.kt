package com.kdresdell.iptvtv.phone

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Ask JP from Search (see JpClient.kt): while the search starts with "JP",
// this shows instead of the results. One card in JP's own colour, then a row
// per channel, movie or series JP pointed to, each with an Add button.
// Same idea as the TV app's JpSearchPanel.kt.
// JP's own colours, the same blue as on the TV, so its card never reads as a result.
private val JpContainer = Color(0xFF17464F)
private val JpAccent = Color(0xFFB0DFE8)
private val JpText = Color(0xFFE4E7E4)

sealed class JpUiState {
    object Idle : JpUiState()
    data class Asking(val question: String) : JpUiState()
    data class Answered(val question: String, val reply: String, val items: List<SearchResult>) : JpUiState()
    data class Failed(val question: String, val message: String) : JpUiState()
}

fun JpUiState.question(): String? = when (this) {
    JpUiState.Idle -> null
    is JpUiState.Asking -> question
    is JpUiState.Answered -> question
    is JpUiState.Failed -> question
}

@Composable
fun JpSearchPanel(
    question: String,
    connected: Boolean,
    state: JpUiState,
    onAsk: () -> Unit,
    onOpenSettings: () -> Unit,
    liveFavorites: List<LiveChannel>,
    vodFavorites: List<VodStream>,
    seriesFavorites: List<SeriesShow>,
    onToggleLiveFavorite: (LiveChannel) -> Unit,
    onToggleMovieFavorite: (VodStream) -> Unit,
    onToggleSeriesFavorite: (SeriesShow) -> Unit,
    modifier: Modifier = Modifier
) {
    val answered = state as? JpUiState.Answered
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val (label, text, onClick) = when {
            !connected -> Triple("JP", AnnotatedString("To ask JP, connect this phone first: Settings › JP."), onOpenSettings)
            state is JpUiState.Asking -> Triple("JP", AnnotatedString("Looking it up… back in a few seconds."), null)
            answered != null -> Triple("JP", boldMarkdown(answered.reply), null)
            state is JpUiState.Failed -> Triple("JP", AnnotatedString("${state.message} Tap to try again."), onAsk)
            question.isBlank() -> Triple("ASK JP", AnnotatedString("Say or type your question after “JP”."), null)
            else -> Triple("ASK JP", AnnotatedString("“$question”  ·  tap to ask"), onAsk)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(JpContainer)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(36.dp).background(JpAccent, CircleShape)
            ) {
                Text("JP", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = JpContainer)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = JpAccent)
                Text(text, style = MaterialTheme.typography.bodyLarge, color = JpText)
            }
        }
        answered?.items?.forEach { item ->
            val (badge, name, saved, toggle) = when (item) {
                is SearchResult.Live -> JpRow("Live", item.channel.name, liveFavorites.any { it.streamId == item.channel.streamId }) { onToggleLiveFavorite(item.channel) }
                is SearchResult.Vod -> JpRow("Movie", item.movie.name, vodFavorites.any { it.streamId == item.movie.streamId }) { onToggleMovieFavorite(item.movie) }
                is SearchResult.Series -> JpRow("Series", item.series.name, seriesFavorites.any { it.seriesId == item.series.seriesId }) { onToggleSeriesFavorite(item.series) }
            }
            val place = if (item is SearchResult.Live) "My TV" else "My Library"
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(TitleFormat.clean(name), style = MaterialTheme.typography.bodyLarge)
                }
                if (saved) {
                    OutlinedButton(onClick = toggle) { Text("Remove from $place") }
                } else {
                    Button(onClick = toggle) { Text("Add to $place") }
                }
            }
        }
    }
}

private data class JpRow(val badge: String, val name: String, val saved: Boolean, val toggle: () -> Unit)

/** JP's answers bold the key item with **markdown**; show that as real bold. */
internal fun boldMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    val parts = text.split("**")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1 && i < parts.size - 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
    }
}

// Settings › JP: connect this phone to an OMT account with a code. The phone
// has a browser, so "Open the page" fills the code in for you.
@Composable
fun JpSettingsContent(jpClient: JpClient, jpName: String?, onJpNameChange: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pairing by remember { mutableStateOf<JpPairing?>(null) }
    var expired by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pairing) {
        val current = pairing ?: return@LaunchedEffect
        while (true) {
            delay(3000)
            when (val status = runCatching { jpClient.pollPairing(current.poll) }.getOrNull()) {
                is JpPairStatus.Connected -> {
                    pairing = null
                    onJpNameChange(status.name)
                    return@LaunchedEffect
                }
                JpPairStatus.Expired -> {
                    pairing = null
                    expired = true
                    return@LaunchedEffect
                }
                else -> Unit
            }
        }
    }
    Text(
        if (jpName != null) {
            "Connected as $jpName. In Search, start with “JP” to ask a question, like “JP where's the Océanic game?”"
        } else {
            "Ask JP from Search: start your search with “JP”, like “JP where's the Océanic game?” First, connect this phone to your OMT account."
        },
        style = MaterialTheme.typography.bodyMedium
    )
    val current = pairing
    when {
        jpName != null -> OutlinedButton(onClick = { jpClient.disconnect(); onJpNameChange(null) }) { Text("Disconnect") }
        current != null -> {
            Text("Type this code on ${current.url} (log in first), or open the page:", style = MaterialTheme.typography.bodyMedium)
            Text(
                current.code.chunked(3).joinToString(" "),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val page = Uri.parse("https://${current.url}?code=${current.code}")
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page)) }
                }) { Text("Open the page") }
                OutlinedButton(onClick = { pairing = null }) { Text("Cancel") }
            }
            Text("Waiting for the code… it works for 10 minutes.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> Button(onClick = {
            error = null
            scope.launch {
                expired = false
                pairing = try {
                    jpClient.startPairing("KD.tv phone (${android.os.Build.MODEL})")
                } catch (e: Exception) {
                    error = "Couldn't reach omt.dresdell.com: ${e.message ?: e.javaClass.simpleName}"
                    null
                }
            }
        }) { Text(if (expired) "The code ran out: get a new one" else "Connect JP") }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}
