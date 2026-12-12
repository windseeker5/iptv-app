package com.kdresdell.iptvtv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme as PhoneMaterialTheme
import androidx.compose.material3.darkColorScheme as phoneDarkColorScheme
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.kdresdell.iptvtv.theme.FocusDefaults
import com.kdresdell.iptvtv.theme.LocalAppColors
import com.kdresdell.iptvtv.theme.RailIcons
import com.kdresdell.iptvtv.theme.appCardBorder
import com.kdresdell.iptvtv.theme.appCardGlow
import com.kdresdell.iptvtv.theme.appCardScale
import com.kdresdell.iptvtv.theme.appIconButtonBorder
import com.kdresdell.iptvtv.theme.appIconButtonGlow
import com.kdresdell.iptvtv.theme.appIconButtonScale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Xtream has no search endpoint. The full live-channel, VOD, and series
// catalogs are each synced once into local SQLite tables (see
// LiveChannelDatabase) and this screen queries them with SQL LIKE instead
// of holding/filtering a big Kotlin list - a real provider's catalog can be
// huge (tens of thousands of entries), and filtering that in the JVM on
// every keystroke caused real ANRs on real hardware.
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    syncState: LoadState<Unit>,
    syncedLiveCount: Int,
    syncedVodCount: Int,
    syncedSeriesCount: Int,
    accountCreatedAt: Long?,
    accountExpiresAt: Long?,
    history: List<String>,
    onSearch: suspend (String) -> List<SearchResult>,
    onRecordHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    isFavorite: (Int) -> Boolean,
    isMovieSaved: (Int) -> Boolean,
    isSeriesSaved: (Int) -> Boolean,
    onPlayLive: (LiveChannel) -> Unit,
    onPlayVod: (VodStream) -> Unit,
    onOpenEpisodes: (SeriesShow) -> Unit,
    onToggleFavorite: (LiveChannel) -> Unit,
    onToggleMovieSaved: (VodStream) -> Unit,
    onToggleSeriesSaved: (SeriesShow) -> Unit,
    getCachedNowPlaying: (Int) -> NowPlayingInfo?,
    // Coming back (Back) from a movie or series page opened from these
    // results: "vod:<id>" / "series:<id>". Focus lands back on that row,
    // not in the search box with the keyboard up (0.26).
    returnFocusKey: String? = null,
    onReturnFocusDone: () -> Unit = {},
    // Ask JP: a search starting with "JP" goes to JP instead (JpClient.kt).
    onAskJp: suspend (String) -> JpUiState = { JpUiState.Failed(it, "JP isn't available here.") },
    // JP's voice: "let me check" when you ask, then the answer read aloud.
    jpVoice: JpVoice? = null
) {
    var results by remember { mutableStateOf<List<SearchResult>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var nowPlaying by remember { mutableStateOf<Map<Int, NowPlayingInfo>>(emptyMap()) }
    val onBackground = MaterialTheme.colorScheme.onBackground
    val focusRequester = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val firstHistoryFocus = remember { FocusRequester() }
    val returnFocus = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()

    // "JP ..." asks JP; anything else is the normal search below.
    val jpQuestion = JpTrigger.question(query)
    var jpState by remember { mutableStateOf<JpUiState>(JpUiState.Idle) }
    val jpFocus = remember { FocusRequester() }
    val latestQuery by androidx.compose.runtime.rememberUpdatedState(query)
    // A different question: the last answer (or a pending one) no longer applies.
    LaunchedEffect(jpQuestion) {
        if (jpState.question() != jpQuestion) {
            jpState = JpUiState.Idle
            jpVoice?.stop()
        }
    }
    // Leaving Search: JP stops talking.
    androidx.compose.runtime.DisposableEffect(jpVoice) { onDispose { jpVoice?.stop() } }
    val askJp: () -> Unit = ask@{
        val question = jpQuestion
        if (question.isNullOrBlank() || jpState is JpUiState.Asking) return@ask
        jpState = JpUiState.Asking(question)
        jpVoice?.checking(question)
        onRecordHistory(query)
        keyboardController?.hide()
        coroutineScope.launch {
            val result = onAskJp(question)
            if (JpTrigger.question(latestQuery) == question) {
                jpState = result
                if (result is JpUiState.Answered) jpVoice?.say(result.voiceUrl)
            }
        }
    }

    // As soon as the local index is ready, jump straight into the text
    // field and pop the keyboard - no reason to make the user navigate to
    // it and press select first.
    LaunchedEffect(syncState) {
        if (syncState is LoadState.Success && returnFocusKey == null) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(query, syncState) {
        if (syncState !is LoadState.Success || query.isBlank() || jpQuestion != null) {
            isSearching = false
            results = emptyList()
            return@LaunchedEffect
        }
        isSearching = true
        delay(300) // debounce - only search once typing pauses
        results = onSearch(query)
        isSearching = false
    }

    // "Now:" comes from the guide cache only - no network call here, so
    // typing in Search never waits on the provider. Channels whose category
    // hasn't been synced (see EpgSync) simply show no "Now:" line.
    LaunchedEffect(results) {
        val liveChannels = results.filterIsInstance<SearchResult.Live>().map { it.channel }
        nowPlaying = withContext(Dispatchers.IO) {
            liveChannels.mapNotNull { channel ->
                getCachedNowPlaying(channel.streamId)?.let { channel.streamId to it }
            }.toMap()
        }
    }

    // §6.4 - results group by content type, single-column list per section
    // (not a grid, not a horizontal shelf - see STYLE_GUIDE.md for why).
    val liveResults = results.filterIsInstance<SearchResult.Live>()
    val vodResults = results.filterIsInstance<SearchResult.Vod>()
    val seriesResults = results.filterIsInstance<SearchResult.Series>()
    val liveIsFirstSection = liveResults.isNotEmpty()
    val vodIsFirstSection = !liveIsFirstSection && vodResults.isNotEmpty()
    val seriesIsFirstSection = !liveIsFirstSection && !vodIsFirstSection && seriesResults.isNotEmpty()
    // Wrap-around runs across all sections as one list: Down on the very last
    // result goes to the very first. Each non-empty section adds one header
    // item ahead of its rows. Up from the first result still goes to the
    // search field, so no wrap that way.
    val resultWrap = rememberListWrap(
        count = results.size,
        headerCount = listOf(liveResults, vodResults, seriesResults).count { it.isNotEmpty() },
        wrapUpFromFirst = false
    )

    // Lazy-list position of the row to come back to (each non-empty
    // section has one header item ahead of its rows), or -1.
    val liveBlock = if (liveResults.isNotEmpty()) 1 + liveResults.size else 0
    val vodBlock = if (vodResults.isNotEmpty()) 1 + vodResults.size else 0
    val returnIndex = when {
        returnFocusKey == null -> -1
        returnFocusKey.startsWith("vod:") -> vodResults.indexOfFirst { "vod:${it.movie.streamId}" == returnFocusKey }
            .let { if (it < 0) -1 else liveBlock + 1 + it }
        returnFocusKey.startsWith("series:") -> seriesResults.indexOfFirst { "series:${it.series.seriesId}" == returnFocusKey }
            .let { if (it < 0) -1 else liveBlock + vodBlock + 1 + it }
        else -> -1
    }
    LaunchedEffect(results) {
        if (returnFocusKey == null || results.isEmpty()) return@LaunchedEffect
        if (returnIndex >= 0) {
            resultWrap.listState.scrollToItem(returnIndex)
            androidx.compose.runtime.withFrameNanos { }
            try {
                returnFocus.requestFocus()
            } catch (e: IllegalStateException) {
                firstResultFocus.requestFocus()
            }
        } else {
            firstResultFocus.requestFocus()
        }
        keyboardController?.hide()
        onReturnFocusDone()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // §4.1 Google TV safe-margin spec is 48dp/24dp - bumped a step
            // further here on explicit user feedback that 48dp still read
            // as too tight for this screen.
            .padding(horizontal = 64.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // App-defined, informational-only cluster: at-a-glance catalog
        // totals + subscription status. Kept as its own tightly-spaced
        // group (not the screen's normal 14dp rhythm) so it reads as a
        // compact strip, not a third of the screen.
        SearchKpiRow(
            liveCount = syncedLiveCount,
            seriesCount = syncedSeriesCount,
            vodCount = syncedVodCount,
            accountCreatedAt = accountCreatedAt,
            accountExpiresAt = accountExpiresAt
        )

        // §6.4 - full-width pill search field only, no mic/settings icon.
        SearchField(
            query = query,
            onQueryChange = onQueryChange,
            enabled = syncState is LoadState.Success,
            focusRequester = focusRequester,
            onSearchImeAction = {
                if (jpQuestion != null) {
                    askJp()
                } else {
                    onRecordHistory(query)
                    keyboardController?.hide()
                }
            },
            // The text field swallows DirectionDown itself (same issue
            // fixed in SettingsScreen.kt) - without this, Down from the
            // search field goes nowhere and results/history are only
            // reachable via touch/Right, never Down.
            onDirectionDown = {
                when {
                    jpQuestion != null -> {
                        runCatching { jpFocus.requestFocus() }
                        coroutineScope.launch {
                            delay(300)
                            keyboardController?.hide()
                        }
                        true
                    }
                    results.isNotEmpty() -> {
                        firstResultFocus.requestFocus()
                        coroutineScope.launch {
                            delay(300)
                            keyboardController?.hide()
                        }
                        true
                    }
                    query.isBlank() && history.isNotEmpty() -> {
                        firstHistoryFocus.requestFocus()
                        coroutineScope.launch {
                            delay(300)
                            keyboardController?.hide()
                        }
                        true
                    }
                    else -> false
                }
            }
        )

        // History only makes sense before a query is typed - once results
        // are showing, this section would just compete with them. Rendered
        // as a vertical stack of small pills, one per row, most recent
        // search at the top (the order SearchHistoryStore already
        // returns) - see STYLE_GUIDE.md §6.4. A wrapping horizontal row was
        // tried, but real-remote D-pad Left/Right between pills didn't feel
        // reliable enough on hardware; a single column needs only Up/Down,
        // and Left from any pill predictably opens the side rail like every
        // other list in the app (see WithRail in SideRail.kt).
        if (query.isBlank() && history.isNotEmpty()) {
            // weight(1f): takes only the height left under the KPI row and
            // search field, so the pill list below can scroll instead of
            // running off the bottom of the screen.
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Historique des recherches",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(
                        // Clearing history removes this very button from
                        // composition (the whole section is conditional on
                        // history.isNotEmpty()) - if it still has focus when
                        // that happens, focus loss was resolving somewhere
                        // unpredictable (observed: the side rail popping
                        // open over the results underneath). Moving focus
                        // back to the search field first, synchronously,
                        // avoids ever losing focus on a node that's about
                        // to disappear.
                        onClick = {
                            focusRequester.requestFocus()
                            onClearHistory()
                        },
                        scale = appIconButtonScale(),
                        border = appIconButtonBorder(),
                        glow = appIconButtonGlow(),
                        // Explicit focused/pressed colors - the IconButton
                        // default focused container is near-white
                        // (`colorScheme.onSurface`), which combined with a
                        // hardcoded icon tint made the icon invisible
                        // (white-on-white) when focused.
                        colors = IconButtonDefaults.colors(
                            containerColor = LocalAppColors.current.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            focusedContainerColor = LocalAppColors.current.selectedSurface,
                            focusedContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        // No explicit tint - inherits LocalContentColor from
                        // the IconButton above, so it follows focus state
                        // instead of staying a fixed color.
                        Icon(
                            imageVector = RailIcons.Trash,
                            contentDescription = "Clear search history",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(history) { index, term ->
                        HistoryPill(
                            term = term,
                            // Same focus-loss fix as the trash button above:
                            // picking a term blanks the query, which hides
                            // this whole section (including the pill that
                            // was just clicked) - reclaim focus on the
                            // search field first so nothing is left focusing
                            // a node that's about to be removed.
                            onClick = {
                                focusRequester.requestFocus()
                                onQueryChange(term)
                            },
                            modifier = if (index == 0) Modifier.focusRequester(firstHistoryFocus) else Modifier
                        )
                    }
                }
            }
        }

        when (syncState) {
            is LoadState.Loading -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PhoneMaterialTheme(colorScheme = phoneDarkColorScheme()) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                    Text(
                        text = "Preparing search - indexed $syncedLiveCount channels, " +
                            "$syncedVodCount movies, $syncedSeriesCount shows so far...",
                        color = onBackground
                    )
                }
            }
            is LoadState.Error -> Text(text = "Could not load channels: ${syncState.message}", color = onBackground)
            is LoadState.Success -> if (jpQuestion != null) {
                JpSearchPanel(
                    question = jpQuestion,
                    state = jpState,
                    onAsk = askJp,
                    isFavorite = isFavorite,
                    isMovieSaved = isMovieSaved,
                    isSeriesSaved = isSeriesSaved,
                    onToggleFavorite = onToggleFavorite,
                    onToggleMovieSaved = onToggleMovieSaved,
                    onToggleSeriesSaved = onToggleSeriesSaved,
                    firstFocus = jpFocus,
                    onAnswerShown = { keyboardController?.hide() },
                    modifier = Modifier.weight(1f)
                )
            } else {
                if (isSearching) {
                    Text(text = "Searching...", color = onBackground)
                } else if (query.isNotBlank() && results.isEmpty()) {
                    Text(text = "No matches", color = onBackground)
                }
                LazyColumn(
                    state = resultWrap.listState,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = resultWrap.keys
                ) {
                    if (liveResults.isNotEmpty()) {
                        item { ResultSectionHeader(title = "Live TV", count = liveResults.size, unit = "channels") }
                        itemsIndexed(liveResults) { index, result ->
                            val firstItemModifier =
                                if (liveIsFirstSection && index == 0) Modifier.focusRequester(firstResultFocus) else Modifier
                            ChannelRow(
                                channel = result.channel,
                                isFavorite = isFavorite(result.channel.streamId),
                                onPlay = { onPlayLive(result.channel) },
                                onToggleFavorite = { onToggleFavorite(result.channel) },
                                subtitle = nowPlaying[result.channel.streamId]?.let { "Now: ${TitleFormat.clean(it.title)}" },
                                playCardModifier = firstItemModifier.then(resultWrap.itemModifier(index)),
                                typeBadge = {
                                    ResultTypeBadge(label = "LIVE", tonalColor = MaterialTheme.colorScheme.primaryContainer)
                                }
                            )
                        }
                    }
                    if (vodResults.isNotEmpty()) {
                        item { ResultSectionHeader(title = "Movies", count = vodResults.size, unit = "titles") }
                        itemsIndexed(vodResults) { index, result ->
                            val firstItemModifier =
                                if (vodIsFirstSection && index == 0) Modifier.focusRequester(firstResultFocus) else Modifier
                            VodRow(
                                movie = result.movie,
                                isSaved = isMovieSaved(result.movie.streamId),
                                onPlay = { onPlayVod(result.movie) },
                                onToggleSaved = { onToggleMovieSaved(result.movie) },
                                playCardModifier = firstItemModifier
                                    .then(if (returnFocusKey == "vod:${result.movie.streamId}") Modifier.focusRequester(returnFocus) else Modifier)
                                    .then(resultWrap.itemModifier(liveResults.size + index))
                            )
                        }
                    }
                    if (seriesResults.isNotEmpty()) {
                        item { ResultSectionHeader(title = "Series", count = seriesResults.size, unit = "titles") }
                        itemsIndexed(seriesResults) { index, result ->
                            val firstItemModifier =
                                if (seriesIsFirstSection && index == 0) Modifier.focusRequester(firstResultFocus) else Modifier
                            SeriesRow(
                                series = result.series,
                                isSaved = isSeriesSaved(result.series.seriesId),
                                onOpenEpisodes = { onOpenEpisodes(result.series) },
                                onToggleSaved = { onToggleSeriesSaved(result.series) },
                                playCardModifier = firstItemModifier
                                    .then(if (returnFocusKey == "series:${result.series.seriesId}") Modifier.focusRequester(returnFocus) else Modifier)
                                    .then(resultWrap.itemModifier(liveResults.size + vodResults.size + index))
                            )
                        }
                    }
                }
            }
        }
    }
}

// §6.4 - single header row per content-type section: Title Large section
// title, muted result count trailing. (Headline Small - 34sp - read as too
// large next to compact result rows; Title Large keeps it as the tallest
// text on screen without dominating.)
@Composable
private fun ResultSectionHeader(title: String, count: Int, unit: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(text = title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        Text(text = "$count $unit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// §6.4 - pill search field: search icon + input only, no label/mic/gear.
// Hand-rolled on BasicTextField (rather than the phone OutlinedTextField
// used before) so it can match the approved visual recipe exactly; keyboard
// behavior (IME search action, DirectionDown handoff to results) is
// preserved unchanged from the previous implementation.
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onSearchImeAction: () -> Unit,
    onDirectionDown: () -> Boolean
) {
    val appColors = LocalAppColors.current
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(targetValue = if (isFocused) FocusDefaults.FocusedScale else 1f, label = "searchFieldScale")
    val borderColor = if (isFocused) appColors.vividAccent else androidx.compose.ui.graphics.Color.Transparent
    val fieldShape = RoundedCornerShape(50)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(appColors.surfaceContainerLow, fieldShape)
            .border(FocusDefaults.OutlineWidth, borderColor, fieldShape)
            .padding(horizontal = 20.dp, vertical = 20.dp)
    ) {
        Icon(
            imageVector = RailIcons.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            if (query.isEmpty()) {
                Text(
                    text = "Search channels, movies, series… or start with “JP” to ask a question",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                enabled = enabled,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(appColors.vividAccent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchImeAction() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { isFocused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                            onDirectionDown()
                        } else {
                            false
                        }
                    }
            )
        }
    }
}

// §6.4 - one past-search term as a small, compact pill: quiet grey fill
// (surface-container, matching the reference mockup) at rest, with the
// standard §5 focus recipe (vivid-accent outline + glow) as the only
// "selected" indicator - no permanent color change. `border`/`glow` are
// passed explicitly with the same pill shape as the container: the Card
// default's focused-border shape does NOT inherit the `shape` parameter, so
// without this the focus outline rendered as a small-radius rectangle
// sitting crooked on top of the fully-rounded fill.
@Composable
private fun HistoryPill(term: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val pillShape = RoundedCornerShape(50)
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = CardDefaults.shape(pillShape),
        colors = CardDefaults.colors(
            containerColor = LocalAppColors.current.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        scale = appCardScale(),
        border = appCardBorder(shape = pillShape),
        glow = appCardGlow()
    ) {
        Text(
            text = term,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

// App-defined - four catalog/account stat tiles above the search field, not
// from the reference mockups. Static/display-only (not focusable): they're
// informational, not another D-pad stop between the rail and the field. The
// expiration tile replaces what used to be a separate progress-bar row
// below this one - same shape as the count tiles, just with a date instead
// of a number, so all four read as one consistent strip.
@Composable
private fun SearchKpiRow(
    liveCount: Int,
    seriesCount: Int,
    vodCount: Int,
    accountCreatedAt: Long?,
    accountExpiresAt: Long?
) {
    // IntrinsicSize.Max + fillMaxHeight on every tile forces all 4 to the
    // same height regardless of content - without this, the Expires tile's
    // smaller date font (vs. the titleLarge counts) made its Column shrink
    // to a shorter intrinsic height than the other three, so the cards read
    // as different shapes even though they share the same corner radius.
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SearchKpiTile(value = liveCount.toString(), label = "Live Channels", modifier = Modifier.weight(1f).fillMaxHeight())
        SearchKpiTile(value = seriesCount.toString(), label = "TV Shows", modifier = Modifier.weight(1f).fillMaxHeight())
        SearchKpiTile(value = vodCount.toString(), label = "Movies", modifier = Modifier.weight(1f).fillMaxHeight())
        // Some providers omit exp_date entirely for lifetime accounts -
        // there's nothing meaningful to show without one.
        if (accountExpiresAt != null) {
            val expiresLabel = remember(accountExpiresAt) {
                SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(accountExpiresAt * 1000))
            }
            // Elapsed fraction of the subscription, same math the old
            // standalone progress bar used - only meaningful when both
            // dates are present and in the right order (lifetime accounts
            // often have no created_at at all).
            val progressFraction = if (accountCreatedAt != null && accountExpiresAt > accountCreatedAt) {
                val nowSeconds = remember { System.currentTimeMillis() / 1000 }
                ((nowSeconds - accountCreatedAt).toFloat() / (accountExpiresAt - accountCreatedAt).toFloat())
                    .coerceIn(0f, 1f)
            } else {
                null
            }
            SearchKpiTile(
                value = expiresLabel,
                label = "Expires",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                valueStyle = MaterialTheme.typography.titleMedium,
                progressFraction = progressFraction
            )
        }
    }
}

@Composable
private fun SearchKpiTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueStyle: TextStyle = MaterialTheme.typography.titleLarge,
    progressFraction: Float? = null
) {
    val tileShape = RoundedCornerShape(10.dp)
    val appColors = LocalAppColors.current
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(appColors.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        // Centered rather than top-aligned: the 3 count tiles are now
        // stretched to match the (taller) Expires tile's height, and
        // centering their 2 lines of text in that extra space reads better
        // than leaving empty space pinned to the bottom.
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)
    ) {
        Text(
            text = value,
            style = valueStyle,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Small ratio indicator instead of tinting the whole card - keeps
        // this tile's background identical to the other three, only this
        // thin bar communicates how far through the subscription period
        // the account is.
        if (progressFraction != null) {
            val trackShape = RoundedCornerShape(50)
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(trackShape)
                    .background(appColors.surfaceContainerHigh)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progressFraction)
                        .clip(trackShape)
                        .background(appColors.vividAccent)
                )
            }
        }
    }
}

private fun JpUiState.question(): String? = when (this) {
    JpUiState.Idle -> null
    is JpUiState.Asking -> question
    is JpUiState.Answered -> question
    is JpUiState.Failed -> question
}
