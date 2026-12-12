package com.kdresdell.iptvtv

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.kdresdell.iptvtv.theme.appCardBorder
import com.kdresdell.iptvtv.theme.appCardGlow
import com.kdresdell.iptvtv.theme.LocalAppColors
import com.kdresdell.iptvtv.theme.appRowCardColors
import com.kdresdell.iptvtv.theme.appRowCardScale

// What Search shows while the search starts with "JP" (see JpTrigger): the
// question goes to JP instead of the local search. One card in JP's own
// colour (the tertiary tone, so it never reads as a normal green result),
// then one row per channel, movie or series JP pointed to, each with an Add
// button (My TV for a channel, My VOD for a movie or series).
sealed class JpUiState {
    object Idle : JpUiState()
    data class Asking(val question: String) : JpUiState()
    data class Answered(val question: String, val reply: String, val items: List<SearchResult>) : JpUiState()
    data class Failed(val question: String, val message: String) : JpUiState()
}

@Composable
fun JpSearchPanel(
    question: String,
    connected: Boolean,
    state: JpUiState,
    onAsk: () -> Unit,
    onOpenSettings: () -> Unit,
    isFavorite: (Int) -> Boolean,
    isMovieSaved: (Int) -> Boolean,
    isSeriesSaved: (Int) -> Boolean,
    onToggleFavorite: (LiveChannel) -> Unit,
    onToggleMovieSaved: (VodStream) -> Unit,
    onToggleSeriesSaved: (SeriesShow) -> Unit,
    // The panel's first focus stop: Down from the search box lands here, and
    // focus moves here by itself when the answer arrives.
    firstFocus: FocusRequester,
    onAnswerShown: () -> Unit,
    modifier: Modifier = Modifier
) {
    val answered = state as? JpUiState.Answered
    LaunchedEffect(answered) {
        if (answered != null) {
            withFrameNanos { }
            runCatching { firstFocus.requestFocus() }
            onAnswerShown()
        }
    }

    // Scrolls: a long answer plus three rows can be taller than what's left
    // of the screen, and the focused row is brought into view.
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val (label, text, onClick) = when {
            !connected -> Triple("JP", AnnotatedString("To ask JP, connect this TV first: Settings › JP."), onOpenSettings)
            state is JpUiState.Asking -> Triple("JP", AnnotatedString("Looking it up… back in a few seconds."), null)
            answered != null -> Triple("JP", boldMarkdown(answered.reply), {})
            state is JpUiState.Failed -> Triple("JP", AnnotatedString("${state.message} Press OK to try again."), onAsk)
            question.isBlank() -> Triple("ASK JP", AnnotatedString("Say or type your question after “JP”."), {})
            else -> Triple("ASK JP", AnnotatedString("“$question”  ·  press Search or OK"), onAsk)
        }
        JpCard(
            label = label,
            text = text,
            onClick = onClick,
            modifier = if (answered == null || answered.items.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier
        )
        answered?.items?.forEachIndexed { index, item ->
            JpItemRow(
                item = item,
                isFavorite = isFavorite,
                isMovieSaved = isMovieSaved,
                isSeriesSaved = isSeriesSaved,
                onToggleFavorite = onToggleFavorite,
                onToggleMovieSaved = onToggleMovieSaved,
                onToggleSeriesSaved = onToggleSeriesSaved,
                buttonModifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
            )
        }
    }
}

@Composable
private fun JpCard(label: String, text: AnnotatedString, onClick: (() -> Unit)?, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val content: @Composable () -> Unit = {
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(36.dp).background(MaterialTheme.colorScheme.tertiary, CircleShape)
            ) {
                Text(text = "JP", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiaryContainer)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                Text(text = text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
    val colors = CardDefaults.colors(
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        focusedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
        focusedContentColor = MaterialTheme.colorScheme.onSurface
    )
    // Always a Card, even while JP thinks (onClick does nothing then): if it
    // stopped being focusable under the focus, focus would drop (the rail opens).
    Card(
        onClick = onClick ?: {},
        modifier = modifier.fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        scale = appRowCardScale(),
        colors = colors,
        border = appCardBorder(shape = shape),
        glow = appCardGlow()
    ) { content() }
}

@Composable
private fun JpItemRow(
    item: SearchResult,
    isFavorite: (Int) -> Boolean,
    isMovieSaved: (Int) -> Boolean,
    isSeriesSaved: (Int) -> Boolean,
    onToggleFavorite: (LiveChannel) -> Unit,
    onToggleMovieSaved: (VodStream) -> Unit,
    onToggleSeriesSaved: (SeriesShow) -> Unit,
    buttonModifier: Modifier
) {
    val (badge, name, button, toggle) = when (item) {
        is SearchResult.Live -> {
            val saved = isFavorite(item.channel.streamId)
            JpRowParts("LIVE", item.channel.name, if (saved) "Remove from My TV" else "Add to My TV") { onToggleFavorite(item.channel) }
        }
        is SearchResult.Vod -> {
            val saved = isMovieSaved(item.movie.streamId)
            JpRowParts("MOVIE", item.movie.name, if (saved) "Remove from My VOD" else "Add to My VOD") { onToggleMovieSaved(item.movie) }
        }
        is SearchResult.Series -> {
            val saved = isSeriesSaved(item.series.seriesId)
            JpRowParts("SERIES", item.series.name, if (saved) "Remove from My VOD" else "Add to My VOD") { onToggleSeriesSaved(item.series) }
        }
    }
    // A full-width row card like the search results (OK adds or removes it):
    // a small button on the right made Left jump into the search box instead
    // of opening the menu, unlike every other list.
    val shape = RoundedCornerShape(8.dp)
    Card(
        onClick = toggle,
        modifier = buttonModifier.fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        scale = appRowCardScale(),
        colors = appRowCardColors(),
        border = appCardBorder(shape = shape),
        glow = appCardGlow()
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            ResultTypeBadge(label = badge, tonalColor = MaterialTheme.colorScheme.primaryContainer)
            Text(
                text = TitleFormat.clean(name),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(text = button, style = MaterialTheme.typography.labelLarge, color = LocalAppColors.current.vividAccent)
        }
    }
}

private data class JpRowParts(val badge: String, val name: String, val button: String, val toggle: () -> Unit)

/** JP's answers bold the key item with **markdown**; show that as real bold. */
internal fun boldMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    val parts = text.split("**")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1 && i < parts.size - 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
    }
}
