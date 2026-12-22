package com.kdresdell.iptvtv

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import com.kdresdell.iptvtv.theme.IptvTvTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Favorites ("My Channel" in the rail) is the app's home screen. The
// persistent side rail (see SideRail.kt) is how you reach the others - it
// is not itself part of this back-stack, it just changes which Screen is
// current, same as selecting a rail item.
// Fullscreen is today's full-screen player. ReducedWithGuide is the new
// Back-from-live destination: the same shared live player, shrunk and
// embedded over the "My TV" EPG guide (FavoritesScreen's GuideMode.Embedded)
// - see [[navigation_model_spec]] for the full Back chain this implements.
// Only ever set for live items; VOD/episode/recording always stay Fullscreen.
private enum class PlayerViewMode { Fullscreen, ReducedWithGuide }

private sealed class Screen {
    data object Settings : Screen()
    data object Help : Screen()
    data object Favorites : Screen()
    data object MyVod : Screen()
    data object WhatsNew : Screen()
    data object Categories : Screen()
    data object Search : Screen()
    data class Channels(val category: LiveCategory) : Screen()
    data class SeriesEpisodes(val series: SeriesShow, val returnTo: Screen) : Screen()
    // The movie page (MovieDetailsScreen) - every movie click lands here first.
    data class MovieDetails(val movie: VodStream, val returnTo: Screen) : Screen()
    // Unifies live/VOD/episode playback under one screen (see PlayableItem)
    // instead of three separate ones - that's what lets the in-player
    // browse overlay switch what's playing without tearing down and
    // rebuilding the whole player (same `when` branch, same call site).
    data class NowPlaying(
        val item: PlayableItem,
        val returnTo: Screen,
        val viewMode: PlayerViewMode = PlayerViewMode.Fullscreen
    ) : Screen()
}

private fun Screen.toRailItem(): RailItem? = when (this) {
    is Screen.Search -> RailItem.Search
    is Screen.Favorites -> RailItem.MyChannel
    is Screen.MyVod -> RailItem.MyVod
    is Screen.WhatsNew -> RailItem.WhatsNew
    is Screen.Categories, is Screen.Channels -> RailItem.Categories
    is Screen.Settings -> RailItem.Settings
    is Screen.Help -> RailItem.Help
    else -> null
}

private fun RailItem.toScreen(): Screen = when (this) {
    RailItem.Search -> Screen.Search
    RailItem.MyChannel -> Screen.Favorites
    RailItem.MyVod -> Screen.MyVod
    RailItem.WhatsNew -> Screen.WhatsNew
    RailItem.Categories -> Screen.Categories
    RailItem.Settings -> Screen.Settings
    RailItem.Help -> Screen.Help
}

// Precomputes everything PlayerScreen needs from a PlayableItem - keeps the
// three content-type cases (live/VOD/episode) in one place instead of
// duplicated across separate screen branches.
// Description + provider rating together, since both come from the same
// API call for VOD/series - separate suspend fields would mean fetching
// twice.
data class ContentDetails(val description: String? = null, val rating: String? = null)

private data class PlayerParams(
    val title: String,
    val iconUrl: String,
    val streamUrl: String,
    val contentId: Int,
    val isLive: Boolean,
    val subtitle: String?,
    val loadDetails: suspend () -> ContentDetails
)

private fun PlayableItem.toPlayerParams(api: XtreamApi, channelDb: LiveChannelDatabase, camera: CameraConfig): PlayerParams = when (this) {
    is PlayableItem.Live -> PlayerParams(
        title = channel.name,
        iconUrl = channel.streamIcon,
        streamUrl = if (DoorbellChannel.isDoorbell(channel.streamId)) DoorbellChannel.rtspUrl(camera) else api.liveStreamUrl(channel.streamId),
        contentId = channel.streamId,
        isLive = true,
        subtitle = null,
        loadDetails = { ContentDetails() }
    )
    is PlayableItem.Vod -> PlayerParams(
        title = movie.name,
        iconUrl = movie.streamIcon,
        streamUrl = api.vodStreamUrl(movie.streamId, movie.containerExtension),
        contentId = movie.streamId,
        isLive = false,
        subtitle = null,
        loadDetails = {
            // Cached on-demand: fetched once, instant on every later open -
            // confirmed on real hardware (2026-09-17) reopening the same
            // movie no longer re-hits the network.
            val cached = withContext(Dispatchers.IO) { channelDb.getCachedVodDetails(movie.streamId) }
            val details = cached ?: api.getVodDetails(movie.streamId).also {
                if (it.description.isNotBlank() || it.backdrop.isNotBlank()) {
                    withContext(Dispatchers.IO) { channelDb.setVodDetails(movie.streamId, it) }
                }
            }
            ContentDetails(details.description.ifBlank { null }, details.rating.ifBlank { null })
        }
    )
    is PlayableItem.Episode -> PlayerParams(
        title = seriesName,
        iconUrl = cover,
        streamUrl = api.seriesEpisodeUrl(episode.episodeId, episode.containerExtension),
        contentId = episode.episodeId,
        isLive = false,
        subtitle = "Season ${episode.season} Episode ${episode.episodeNum}" +
            episode.title.let { if (it.isNotBlank()) " - $it" else "" },
        loadDetails = { ContentDetails(episode.description.ifBlank { null }) }
    )
    is PlayableItem.Recording -> PlayerParams(
        title = RecordingStorage.displayName(file),
        iconUrl = "",
        streamUrl = file.toURI().toString(),
        contentId = file.absolutePath.hashCode(),
        isLive = false,
        subtitle = java.text.SimpleDateFormat("MMM d - HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(file.lastModified())),
        loadDetails = { ContentDetails() }
    )
}

// How often the background guide refresh re-checks whether the cache is
// stale (a cheap local query - it only downloads when something is), and how
// long it waits after a failed download before trying again.
private const val EPG_CHECK_INTERVAL_MILLIS = 60 * 60 * 1000L
private const val EPG_RETRY_INTERVAL_MILLIS = 10 * 60 * 1000L

// App-update checks: infrequent enough not to bother the update server, but
// frequent enough that a device left running for days still notices a new
// release without needing a manual restart.
private const val UPDATE_CHECK_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L
private const val UPDATE_RETRY_INTERVAL_MILLIS = 30 * 60 * 1000L

class MainActivity : ComponentActivity() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppMemory.onTrimMemory(applicationContext, level)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(applicationContext)
        // Memory diet (see AppMemory.kt): crashes and abnormal closes go to
        // the Settings log, and pictures/video buffers are kept small.
        CrashCatcher.install(applicationContext)
        AppMemory.logLastExit(applicationContext)
        AppMemory.logDevice(applicationContext)
        AppMemory.installImageLoader(applicationContext)
        WatchHistory.init(applicationContext)
        FriendsLoved.init(applicationContext)
        setContent {
          IptvTvTheme {
            val context = LocalContext.current
            val activity = context as Activity
            // Single ExoPlayer for live playback, shared between full-screen
            // and the reduced/embedded guide view - see LivePlaybackHolder's
            // doc for why (continuous playback across Back/OK, and a
            // deterministic release() point for the exit-audio fix below).
            val livePlaybackHolder = remember { LivePlaybackHolder(context) }
            // The app's one, uniform exit gesture (Back while the side rail
            // is focused, from any screen - see WithRail in SideRail.kt).
            // Explicitly releasing the shared player before finishing is
            // what fixes the Fire TV bug where audio kept playing after
            // exit: it no longer depends on whatever the OS's default back
            // behavior happens to be on a given device.
            //
            // Since 0.24 that gesture first asks "Exit KD.tv?" (No by
            // default, see ExitConfirmDialog) - testers kept leaving the app
            // by accident while only meaning to close the menu. Both callers
            // (WithRail's menu and the player's own menu) go through here,
            // so the box is shown once, at the top of the tree, below.
            var showExitConfirm by remember { mutableStateOf(false) }
            val onExitApp: () -> Unit = { showExitConfirm = true }
            val exitNow: () -> Unit = {
                livePlaybackHolder.release()
                activity.finishAndRemoveTask()
            }
            val prefs = remember { ProviderPrefs(context) }
            val favoritesStore = remember { FavoritesStore(context) }
            val channelDb = remember { LiveChannelDatabase(context) }
            val lastWatchedStore = remember { LastWatchedStore(context) }
            val searchHistoryStore = remember { SearchHistoryStore(context) }
            val vodFavoritesStore = remember { VodFavoritesStore(context) }
            // Ask JP from Search (JpClient.kt), with this TV's IPTV login.
            val jpClient = remember { JpClient(context) }
            val jpVoice = rememberJpVoice()
            var credentials by remember { mutableStateOf(prefs.load()) }
            val cameraPrefs = remember { CameraPrefs(context) }
            var camera by remember { mutableStateOf(cameraPrefs.load()) }
            // The doorbell is injected here, never persisted (see DoorbellChannel).
            var favorites by remember { mutableStateOf(DoorbellChannel.withDoorbell(favoritesStore.load(), camera)) }
            var lastWatchedStreamId by remember { mutableStateOf(lastWatchedStore.getLastWatched()) }
            var searchHistory by remember { mutableStateOf(searchHistoryStore.load()) }
            var savedMovies by remember { mutableStateOf(vodFavoritesStore.loadMovies()) }
            var savedSeries by remember { mutableStateOf(vodFavoritesStore.loadSeries()) }
            var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
            val coroutineScope = rememberCoroutineScope()
            // Keeps checking for the life of the app, same pattern as the
            // guide/catalog refresh loops below - a one-shot check here used
            // to mean a device left running for days would never notice a
            // new release without a manual restart.
            LaunchedEffect(Unit) {
                while (true) {
                    val retryDelay = try {
                        val update = UpdateChecker().checkForUpdate()
                        if (update != null && update.versionCode > BuildConfig.VERSION_CODE) {
                            availableUpdate = update
                        }
                        UPDATE_CHECK_INTERVAL_MILLIS
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.log("Update check failed: ${e.javaClass.simpleName}: ${e.message}")
                        UPDATE_RETRY_INTERVAL_MILLIS
                    }
                    delay(retryDelay)
                }
            }
            val onUpdateClick: () -> Unit = {
                val update = availableUpdate
                if (update != null && BuildConfig.PLAY_STORE) {
                    // Play version: Google Play installs the update (see PlayStoreUpdate)
                    PlayStoreUpdate.start(context)
                } else if (update != null) {
                    val checker = UpdateChecker()
                    coroutineScope.launch {
                        try {
                            val apkFile = checker.downloadApk(context, update)
                            checker.installApk(context, apkFile)
                        } catch (e: Exception) {
                            AppLog.log("Update install failed: ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }
                }
            }
            var searchQuery by remember { mutableStateOf("") }
            // Row to re-focus when Back returns to Search from a movie or
            // series page (see SearchScreen.returnFocusKey).
            var searchReturnKey by remember { mutableStateOf<String?>(null) }
            // Computed once, at cold start: launch straight into the last
            // watched channel if it's still among the favorites, otherwise
            // the first favorite in guide order, otherwise the Favorites
            // list itself (e.g. no favorites yet).
            var screen by remember {
                mutableStateOf<Screen>(
                    when {
                        !credentials.isComplete -> Screen.Settings
                        else -> {
                            val startChannel = lastWatchedStreamId?.let { id -> favorites.find { it.streamId == id } }
                                ?: favorites.firstOrNull()
                            if (startChannel != null) {
                                Screen.NowPlaying(PlayableItem.Live(startChannel), returnTo = Screen.Favorites)
                            } else {
                                Screen.Favorites
                            }
                        }
                    }
                )
            }

            // Tracks whichever live channel is currently showing, so the next
            // cold start can resume it (see the startup `when` above).
            LaunchedEffect(screen) {
                val item = (screen as? Screen.NowPlaying)?.item
                if (item is PlayableItem.Live && !DoorbellChannel.isDoorbell(item.channel.streamId)) {
                    lastWatchedStreamId = item.channel.streamId
                    lastWatchedStore.setLastWatched(item.channel.streamId)
                }
            }

            val isFavorite: (Int) -> Boolean = { id -> favorites.any { it.streamId == id } }
            val toggleFavorite: (LiveChannel) -> Unit = toggle@{ channel ->
                // The doorbell comes and goes with its Settings entry, not the star.
                if (DoorbellChannel.isDoorbell(channel.streamId)) return@toggle
                favorites = DoorbellChannel.withDoorbell(favoritesStore.toggle(channel, favorites), camera)
            }
            val onSaveCamera: (CameraConfig) -> Unit = { saved ->
                cameraPrefs.save(saved)
                camera = saved
                favorites = DoorbellChannel.withDoorbell(favorites, saved)
            }
            val guideRecording = remember { GuideRecordingBridge() }
            // Bridges FavoritesScreen's internal EPG cursor state up to
            // WithRail's onDirectionLeft (My TV/BrowseOnly only - see
            // WithRail's doc for why this indirection is needed at all).
            val guideLeftHandler = remember { mutableStateOf<() -> Boolean>({ false }) }
            val isMovieSaved: (Int) -> Boolean = { id -> savedMovies.any { it.streamId == id } }
            val isSeriesSaved: (Int) -> Boolean = { id -> savedSeries.any { it.seriesId == id } }
            val toggleMovieSaved: (VodStream) -> Unit = { movie ->
                savedMovies = vodFavoritesStore.toggleMovie(movie, savedMovies)
            }
            val toggleSeriesSaved: (SeriesShow) -> Unit = { series ->
                savedSeries = vodFavoritesStore.toggleSeries(series, savedSeries)
            }
            val onSelectRail: (RailItem) -> Unit = { item -> screen = item.toScreen() }
            // JP's answer, with the channels and titles it points to looked up
            // in the local catalog (what Add to My TV / My VOD needs). A game's
            // event channel can be newer than this TV's list: kept by its id.
            val askJp: suspend (String) -> JpUiState = { question ->
                try {
                    val answer = jpClient.ask(question, credentials)
                    val items = withContext(Dispatchers.IO) {
                        answer.items.mapNotNull { item ->
                            channelDb.findById(item.kind, item.id)
                                ?: if (item.kind == "live") SearchResult.Live(LiveChannel(item.id, item.name, "")) else null
                        }
                    }
                    JpUiState.Answered(question, answer.reply.ifBlank { "JP had no answer." }, items, answer.voiceUrl)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: JpNotAllowedException) {
                    JpUiState.Failed(question, e.message.orEmpty())
                } catch (e: Exception) {
                    AppLog.log("Ask JP failed: ${e.javaClass.simpleName}: ${e.message}")
                    JpUiState.Failed(question, "JP couldn't answer (${e.message ?: "no connection"}).")
                }
            }

            // Shared across both places that show the EPG timeline grid (the
            // My TV home screen and the OK-button info+guide overlay while
            // watching live) so there's exactly one cache and one sync, not
            // two - and so the guide has fresh data no matter which of those
            // two screens is current when it's opened.
            //
            // Screens only ever read the local cache (instant); EpgSync
            // fills it from the provider's xmltv.php in the background and
            // does nothing at all while the cache is fresh. Kept off the
            // critical path on purpose - the guide file is ~74MB, and this
            // TV's CPU is shared with video decoding.
            val epgApi = remember(credentials) { XtreamApi(credentials) }
            val epgSync = remember(credentials) { EpgSync(epgApi, channelDb) }
            var epgWindows by remember { mutableStateOf<Map<Int, List<EpgProgram>>>(emptyMap()) }
            LaunchedEffect(favorites, epgSync) {
                suspend fun loadCache(): Map<Int, List<EpgProgram>> = withContext(Dispatchers.IO) {
                    favorites.associate { channel ->
                        channel.streamId to channelDb.getCachedEpgWindow(channel.streamId)
                    }
                }
                // Reload whenever any download finishes - this one's, the
                // player's (see EpgSync.updates) or "Refresh list now".
                launch { epgSync.updates.collect { epgWindows = loadCache() } }
                // Let the first screen (and a default channel's video) come
                // up before any background download starts competing for
                // CPU and network.
                delay(3_000L)
                while (true) {
                    val retryDelay = try {
                        epgSync.refreshIfStale(favorites)
                        EPG_CHECK_INTERVAL_MILLIS
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.log("Guide refresh failed: ${e.javaClass.simpleName}: ${e.message}")
                        EPG_RETRY_INTERVAL_MILLIS
                    }
                    delay(retryDelay)
                }
            }

            // What's New's daily background refresh (provider lists + IMDb
            // scores, see CatalogRefresher). Same idea as the guide refresh
            // above: wait for the first screen to settle, then check hourly
            // whether anything is older than a day. The screen itself only
            // reads what this has already stored.
            var whatsNewVersion by remember { mutableStateOf(0) }

            // "Loved it" (FriendsLoved): a failed press's message on the
            // current page, and the press waiting for the name question.
            var lovedMessage by remember { mutableStateOf<String?>(null) }
            var lovedAskingName by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
            LaunchedEffect(screen) { lovedMessage = null }
            fun sendLoved(kind: String, title: String, id: Int, loved: Boolean, newName: String? = null) {
                coroutineScope.launch {
                    try {
                        val tmdb = withContext(Dispatchers.IO) { channelDb.tmdbOf(kind, id) }
                        FriendsLoved.setLoved(credentials, kind, title, tmdb, loved, newName)
                        lovedMessage = null
                        // Shows in Discover's "Loved by friends" right away.
                        FriendsLoved.refreshIfStale(credentials, force = true)
                        if (FriendsLoved.rematchIfNeeded(channelDb)) whatsNewVersion++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lovedMessage = e.message
                    }
                }
            }
            // kind: FriendsLoved.MOVIE or SERIES; id: the movie's stream id or the series id.
            val toggleLoved: (String, String, Int) -> Unit = { kind, title, id ->
                val loved = !FriendsLoved.isLoved(kind, title)
                if (loved && FriendsLoved.name.isBlank()) {
                    lovedAskingName = Triple(kind, title, id)
                } else {
                    sendLoved(kind, title, id, loved)
                }
            }

            // Settings' "Last updated" line - refreshed after the automatic
            // refresh too, not only after "Refresh list now".
            var lastListRefreshMillis by remember { mutableStateOf(channelDb.lastCatalogSyncMillis()) }
            // True while the automatic refresh downloads the provider lists:
            // shows AutoRefreshNotice in the corner.
            var autoRefreshing by remember { mutableStateOf(false) }
            val catalogRefresher = remember(credentials) { CatalogRefresher(XtreamApi(credentials), channelDb) }
            LaunchedEffect(catalogRefresher) {
                if (!credentials.isComplete) return@LaunchedEffect
                // What's Hot lists right away: a small download matched to the
                // catalog already on the device, so What's New works within
                // seconds of launch even on boxes that kill the app in the
                // background before the slower daily refresh finishes.
                try {
                    if (catalogRefresher.refreshWhatsIfStale()) whatsNewVersion++
                    // What friends loved (small, from OMT): for Discover and the pages' "Loved by".
                    FriendsLoved.refreshIfStale(credentials)
                    if (FriendsLoved.rematchIfNeeded(channelDb)) whatsNewVersion++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.log("What's Hot download failed: ${e.javaClass.simpleName}: ${e.message}")
                }
                // Short wait so the first channel starts playing before the
                // big downloads begin (was 60 s, which on a box that closes
                // background apps meant the refresh often never ran).
                delay(10_000L)
                while (true) {
                    try {
                        autoRefreshing = catalogRefresher.isCatalogStale()
                        if (autoRefreshing) AppLog.log("Automatic list refresh started")
                        val startedAt = System.currentTimeMillis()
                        if (catalogRefresher.refreshIfStale()) whatsNewVersion++
                        // A new catalog: find friends' picks in it again.
                        if (FriendsLoved.rematchIfNeeded(channelDb)) whatsNewVersion++
                        if (autoRefreshing) {
                            AppLog.log("Automatic list refresh finished in ${(System.currentTimeMillis() - startedAt) / 1000} s")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.log("Daily refresh failed: ${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        autoRefreshing = false
                        lastListRefreshMillis = channelDb.lastCatalogSyncMillis()
                    }
                    delay(60L * 60 * 1000)
                }
            }

            // Settings' "Refresh list now". Launched on the activity-wide
            // scope, not the Settings screen's, so leaving Settings mid-way
            // doesn't cancel the download.
            var listRefreshStep by remember { mutableStateOf<ListRefreshProgress?>(null) }
            var listRefreshError by remember { mutableStateOf<String?>(null) }
            val onRefreshList: () -> Unit = {
                if (listRefreshStep == null) {
                    listRefreshError = null
                    listRefreshStep = ListRefreshProgress(0, 5, "Connecting to your provider...")
                    coroutineScope.launch {
                        try {
                            catalogRefresher.refreshAll { progress -> listRefreshStep = progress }
                            // The guide too - it used not to be part of this,
                            // so a manual refresh never fixed an empty guide.
                            listRefreshStep = ListRefreshProgress(5, 5, "Downloading the TV guide...")
                            epgSync.refreshIfStale(favorites, force = true)
                            whatsNewVersion++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.log("Manual list refresh failed: ${e.javaClass.simpleName}: ${e.message}")
                            listRefreshError = e.message ?: "Unknown error"
                        } finally {
                            listRefreshStep = null
                            lastListRefreshMillis = channelDb.lastCatalogSyncMillis()
                        }
                    }
                }
            }

            // Settings' "Refresh What's Hot now": just the OMT lists, so it
            // is quick and safe to press while debugging.
            var whatsStatus by remember { mutableStateOf(channelDb.whatsStatus()) }
            var whatsRefreshing by remember { mutableStateOf(false) }
            val onRefreshWhats: () -> Unit = {
                if (!whatsRefreshing) {
                    whatsRefreshing = true
                    coroutineScope.launch {
                        try {
                            catalogRefresher.refreshWhatsNow()
                            whatsNewVersion++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.log("Manual What's Hot refresh failed: ${e.javaClass.simpleName}: ${e.message}")
                        } finally {
                            whatsRefreshing = false
                            whatsStatus = channelDb.whatsStatus()
                        }
                    }
                }
            }
            // The automatic launch/daily refreshes also update the status.
            LaunchedEffect(whatsNewVersion) { whatsStatus = channelDb.whatsStatus() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // After the live reconnect gave up, OK tries again - from
                    // any screen, before that screen's own OK handling.
                    .onPreviewKeyEvent { event ->
                        val isOk = event.key == Key.DirectionCenter || event.key == Key.Enter
                        if (isOk && livePlaybackHolder.connection == LiveConnection.GaveUp) {
                            if (event.type == KeyEventType.KeyUp) livePlaybackHolder.retryNow()
                            true
                        } else {
                            false
                        }
                    }
            ) {
            when (val currentScreen = screen) {
                is Screen.Settings -> {
                    if (!credentials.isComplete) {
                        // First run: full screen, no rail yet (nothing else works
                        // without credentials).
                        SettingsScreen(
                            initial = credentials,
                            onSave = { saved ->
                                prefs.save(saved)
                                credentials = saved
                                screen = Screen.Favorites
                            },
                            availableUpdate = availableUpdate,
                            onUpdateClick = onUpdateClick,
                            cameraInitial = camera,
                            onSaveCamera = onSaveCamera
                        )
                    } else {
                        WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                            SettingsScreen(
                                initial = credentials,
                                onSave = { saved ->
                                    prefs.save(saved)
                                    credentials = saved
                                    screen = Screen.Favorites
                                },
                                availableUpdate = availableUpdate,
                                onUpdateClick = onUpdateClick,
                                cameraInitial = camera,
                                onSaveCamera = onSaveCamera,
                                lastListRefreshMillis = lastListRefreshMillis,
                                listRefreshStep = listRefreshStep,
                                listRefreshError = listRefreshError,
                                onRefreshList = onRefreshList
                            )
                        }
                    }
                }

                is Screen.Help -> {
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        HelpScreen()
                    }
                }

                is Screen.Favorites -> {
                    WithRail(
                        selected = currentScreen.toRailItem(),
                        onSelectRail = onSelectRail,
                        hasSettingsAlert = availableUpdate != null,
                        onExitApp = onExitApp,
                        onDirectionLeft = { guideLeftHandler.value() }
                    ) {
                        FavoritesScreen(
                            favorites = favorites,
                            epgWindows = epgWindows,
                            tunedStreamId = lastWatchedStreamId,
                            streamUrlFor = { id -> if (DoorbellChannel.isDoorbell(id)) DoorbellChannel.rtspUrl(camera) else epgApi.liveStreamUrl(id) },
                            onPlay = { channel ->
                                screen = Screen.NowPlaying(PlayableItem.Live(channel), returnTo = Screen.Favorites)
                            },
                            onRemove = toggleFavorite,
                            onProvideDirectionLeftHandler = { handler -> guideLeftHandler.value = handler },
                            onRecordShow = { channel, minutes ->
                                guideRecording.pendingMinutes = minutes
                                screen = Screen.NowPlaying(
                                    PlayableItem.Live(channel),
                                    returnTo = Screen.Favorites,
                                    viewMode = PlayerViewMode.ReducedWithGuide
                                )
                            }
                        )
                    }
                }

                is Screen.Categories -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    var categoriesState by remember(credentials) {
                        mutableStateOf<LoadState<List<LiveCategory>>>(LoadState.Loading)
                    }
                    LaunchedEffect(credentials) {
                        categoriesState = try {
                            LoadState.Success(api.getLiveCategories())
                        } catch (e: Exception) {
                            AppLog.log("Load categories failed: ${e.javaClass.simpleName}: ${e.message}")
                            LoadState.Error(e.message ?: "Unknown error")
                        }
                    }
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        CategoryListScreen(
                            state = categoriesState,
                            onSelectCategory = { category -> screen = Screen.Channels(category) }
                        )
                    }
                }

                is Screen.Channels -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    var channelsState by remember(currentScreen.category) {
                        mutableStateOf<LoadState<List<LiveChannel>>>(LoadState.Loading)
                    }
                    LaunchedEffect(currentScreen.category) {
                        channelsState = try {
                            LoadState.Success(api.getLiveStreams(currentScreen.category.categoryId))
                        } catch (e: Exception) {
                            AppLog.log("Load channels failed (${currentScreen.category.categoryName}): ${e.javaClass.simpleName}: ${e.message}")
                            LoadState.Error(e.message ?: "Unknown error")
                        }
                    }
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        ChannelListScreen(
                            categoryName = currentScreen.category.categoryName,
                            state = channelsState,
                            isFavorite = isFavorite,
                            onSelectChannel = { channel ->
                                screen = Screen.NowPlaying(PlayableItem.Live(channel), returnTo = currentScreen)
                            },
                            onToggleFavorite = toggleFavorite,
                            onBack = { screen = Screen.Categories },
                            streamUrlFor = { id -> api.liveStreamUrl(id) }
                        )
                    }
                }

                is Screen.Search -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    var syncState by remember(credentials) {
                        mutableStateOf<LoadState<Unit>>(LoadState.Loading)
                    }
                    var syncedLiveCount by remember(credentials) { mutableStateOf(0) }
                    var syncedVodCount by remember(credentials) { mutableStateOf(0) }
                    var syncedSeriesCount by remember(credentials) { mutableStateOf(0) }
                    // §6.4 subscription progress bar - fetched once,
                    // independently of the catalog sync above (a failure
                    // here should never block search).
                    var accountInfo by remember(credentials) { mutableStateOf<AccountInfo?>(null) }
                    LaunchedEffect(credentials) {
                        accountInfo = try {
                            api.getAccountInfo()
                        } catch (e: Exception) {
                            AppLog.log("Load account info failed: ${e.javaClass.simpleName}: ${e.message}")
                            null
                        }
                    }
                    LaunchedEffect(credentials) {
                        syncState = try {
                            if (channelDb.isEmpty()) {
                                api.syncAllLiveChannelsInto(channelDb) { count -> syncedLiveCount = count }
                            }
                            if (channelDb.isVodEmpty()) {
                                api.syncAllVodStreamsInto(channelDb) { count -> syncedVodCount = count }
                            }
                            if (channelDb.isSeriesEmpty()) {
                                api.syncAllSeriesInto(channelDb) { count -> syncedSeriesCount = count }
                            }
                            // The counters above only move while a sync is
                            // actually running - on a returning session the
                            // catalog is already populated and every sync
                            // call is skipped, so read the real totals back
                            // from the database instead of leaving them at 0.
                            syncedLiveCount = channelDb.countLiveChannels()
                            syncedVodCount = channelDb.countVodStreams()
                            syncedSeriesCount = channelDb.countSeries()
                            LoadState.Success(Unit)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            // Normal path when the user leaves Search before
                            // the sync finishes - confirmed on real hardware
                            // (2026-09-17) this was getting caught below and
                            // logged as a scary "Catalog sync failed" for
                            // completely ordinary navigation, same class of
                            // bug as PlayerScreen's recording coroutine (see
                            // startRecording). Rethrown instead so it just
                            // completes the coroutine like any cancellation.
                            throw e
                        } catch (e: Exception) {
                            AppLog.log("Catalog sync failed: ${e.javaClass.simpleName}: ${e.message}")
                            LoadState.Error(e.message ?: "Unknown error")
                        }
                    }
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        SearchScreen(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            syncState = syncState,
                            syncedLiveCount = syncedLiveCount,
                            syncedVodCount = syncedVodCount,
                            syncedSeriesCount = syncedSeriesCount,
                            accountCreatedAt = accountInfo?.createdAtEpochSeconds,
                            accountExpiresAt = accountInfo?.expDateEpochSeconds,
                            history = searchHistory,
                            onSearch = { query -> withContext(Dispatchers.IO) { channelDb.searchAll(query) } },
                            onRecordHistory = { term -> searchHistory = searchHistoryStore.add(term) },
                            onClearHistory = { searchHistory = searchHistoryStore.clear() },
                            isFavorite = isFavorite,
                            isMovieSaved = isMovieSaved,
                            isSeriesSaved = isSeriesSaved,
                            onPlayLive = { channel ->
                                screen = Screen.NowPlaying(PlayableItem.Live(channel), returnTo = Screen.Search)
                            },
                            onPlayVod = { movie ->
                                searchReturnKey = "vod:${movie.streamId}"
                                screen = Screen.MovieDetails(movie, returnTo = Screen.Search)
                            },
                            onOpenEpisodes = { series ->
                                searchReturnKey = "series:${series.seriesId}"
                                screen = Screen.SeriesEpisodes(series, returnTo = Screen.Search)
                            },
                            onToggleFavorite = toggleFavorite,
                            onToggleMovieSaved = toggleMovieSaved,
                            onToggleSeriesSaved = toggleSeriesSaved,
                            getCachedNowPlaying = { id -> channelDb.getCachedNowPlaying(id) },
                            returnFocusKey = searchReturnKey,
                            onReturnFocusDone = { searchReturnKey = null },
                            onAskJp = askJp,
                            jpVoice = jpVoice
                        )
                    }
                }

                is Screen.MyVod -> {
                    // Recordings only ever show here when the Settings
                    // toggle is on (see RecordingPrefs) - listRecordings
                    // already returns empty with no drive attached, so
                    // together this matches todo.md's "enabled AND a USB
                    // drive is attached" requirement without a separate flag.
                    fun loadVisibleRecordings() =
                        if (RecordingPrefs.isEnabled(context)) RecordingStorage.listRecordings(context) else emptyList()
                    var recordings by remember { mutableStateOf(loadVisibleRecordings()) }
                    LaunchedEffect(currentScreen) {
                        recordings = loadVisibleRecordings()
                    }
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        MyVodScreen(
                            savedMovies = savedMovies,
                            savedSeries = savedSeries,
                            recordings = recordings,
                            onPlayMovie = { movie ->
                                screen = Screen.MovieDetails(movie, returnTo = Screen.MyVod)
                            },
                            onOpenEpisodes = { series -> screen = Screen.SeriesEpisodes(series, returnTo = Screen.MyVod) },
                            onPlayRecording = { file ->
                                screen = Screen.NowPlaying(PlayableItem.Recording(file), returnTo = Screen.MyVod)
                            },
                            onRemoveMovie = toggleMovieSaved,
                            onRemoveSeries = toggleSeriesSaved,
                            onDeleteRecording = { file ->
                                RecordingStorage.deleteRecording(file)
                                recordings = loadVisibleRecordings()
                            }
                        )
                    }
                }

                is Screen.WhatsNew -> {
                    var whatsNewState by remember { mutableStateOf<LoadState<WhatsNewContent>>(LoadState.Loading) }
                    // Reads the local database only (a couple of quick
                    // queries); reloads after each background refresh.
                    LaunchedEffect(whatsNewVersion) {
                        whatsNewState = try {
                            LoadState.Success(withContext(Dispatchers.IO) {
                                var content = WhatsNewContent.load(channelDb)
                                // Nothing matched yet (first launch, or the launch
                                // download failed): try once more right now.
                                if (content.isEmpty && catalogRefresher.refreshWhatsIfStale()) {
                                    content = WhatsNewContent.load(channelDb)
                                }
                                content
                            })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.log("What's New failed: ${e.javaClass.simpleName}: ${e.message}")
                            LoadState.Error(e.message ?: "Unknown error")
                        }
                        // Friends' picks are shown from the copy kept on the
                        // device; a newer list from OMT redraws the screen.
                        FriendsLoved.refreshIfStale(credentials)
                        if (FriendsLoved.rematchIfNeeded(channelDb)) whatsNewVersion++
                    }
                    WithRail(selected = currentScreen.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp) {
                        WhatsNewScreen(
                            state = whatsNewState,
                            isMovieSaved = isMovieSaved,
                            isSeriesSaved = isSeriesSaved,
                            onPlayMovie = { movie ->
                                screen = Screen.MovieDetails(movie, returnTo = Screen.WhatsNew)
                            },
                            onOpenEpisodes = { series -> screen = Screen.SeriesEpisodes(series, returnTo = Screen.WhatsNew) },
                            onToggleMovieSaved = toggleMovieSaved,
                            onToggleSeriesSaved = toggleSeriesSaved,
                            whatsStatus = whatsStatus,
                            whatsRefreshing = whatsRefreshing,
                            onRefreshWhats = onRefreshWhats
                        )
                    }
                }

                is Screen.SeriesEpisodes -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    var episodesState by remember(currentScreen.series) {
                        mutableStateOf<LoadState<SeriesDetails>>(LoadState.Loading)
                    }
                    LaunchedEffect(currentScreen.series) {
                        episodesState = try {
                            // Cached on-demand, same as VOD details above -
                            // reopening the same series' episode list is
                            // instant after the first fetch.
                            val cached = withContext(Dispatchers.IO) {
                                channelDb.getCachedSeriesDetails(currentScreen.series.seriesId)
                            }
                            val details = cached ?: api.getSeriesEpisodes(currentScreen.series.seriesId).also {
                                withContext(Dispatchers.IO) {
                                    channelDb.setSeriesDetails(currentScreen.series.seriesId, it)
                                }
                            }
                            LoadState.Success(details)
                        } catch (e: Exception) {
                            AppLog.log("Load episodes failed (${currentScreen.series.name}): ${e.javaClass.simpleName}: ${e.message}")
                            LoadState.Error(e.message ?: "Unknown error")
                        }
                    }
                    WithRail(selected = null, onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp, onBack = { screen = currentScreen.returnTo }) {
                        SeriesEpisodesScreen(
                            seriesName = currentScreen.series.name,
                            seriesCover = currentScreen.series.cover,
                            state = episodesState,
                            isLoved = FriendsLoved.isLoved(FriendsLoved.SERIES, currentScreen.series.name),
                            lovedBy = FriendsLoved.lovedBy(FriendsLoved.SERIES, currentScreen.series.name, currentScreen.series.tmdb),
                            lovedMessage = lovedMessage,
                            onToggleLoved = { toggleLoved(FriendsLoved.SERIES, currentScreen.series.name, currentScreen.series.seriesId) },
                            onSelectEpisode = { episode ->
                                screen = Screen.NowPlaying(
                                    PlayableItem.Episode(
                                        episode = episode,
                                        seriesName = currentScreen.series.name,
                                        cover = currentScreen.series.cover,
                                        playlist = (episodesState as? LoadState.Success)?.data?.episodes.orEmpty()
                                    ),
                                    returnTo = currentScreen
                                )
                            }
                        )
                    }
                }

                is Screen.MovieDetails -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    val movie = currentScreen.movie
                    var detailsState by remember(movie) { mutableStateOf<LoadState<VodDetails>>(LoadState.Loading) }
                    LaunchedEffect(movie) {
                        // Same on-demand cache as the player's info overlay:
                        // the first open asks the provider, later ones are instant.
                        val cached = withContext(Dispatchers.IO) { channelDb.getCachedVodDetails(movie.streamId) }
                        val details = cached ?: api.getVodDetails(movie.streamId).also {
                            // getVodDetails returns all-blank on failure; don't
                            // cache that, so the next open tries again.
                            if (it.description.isNotBlank() || it.backdrop.isNotBlank()) {
                                withContext(Dispatchers.IO) { channelDb.setVodDetails(movie.streamId, it) }
                            }
                        }
                        detailsState = LoadState.Success(details)
                    }
                    WithRail(selected = currentScreen.returnTo.toRailItem(), onSelectRail = onSelectRail, hasSettingsAlert = availableUpdate != null, onExitApp = onExitApp, onBack = { screen = currentScreen.returnTo }) {
                        MovieDetailsScreen(
                            movie = movie,
                            state = detailsState,
                            isSaved = isMovieSaved(movie.streamId),
                            onPlay = { screen = Screen.NowPlaying(PlayableItem.Vod(movie), returnTo = currentScreen) },
                            onStartOver = { screen = Screen.NowPlaying(PlayableItem.Vod(movie, fromStart = true), returnTo = currentScreen) },
                            onToggleSaved = { toggleMovieSaved(movie) },
                            isLoved = FriendsLoved.isLoved(FriendsLoved.MOVIE, movie.name),
                            lovedBy = FriendsLoved.lovedBy(FriendsLoved.MOVIE, movie.name, movie.tmdb),
                            lovedMessage = lovedMessage,
                            onToggleLoved = { toggleLoved(FriendsLoved.MOVIE, movie.name, movie.streamId) }
                        )
                    }
                }

                is Screen.NowPlaying -> {
                    val api = remember(credentials) { XtreamApi(credentials) }
                    // PlayerScreen consumes Back directly in its own
                    // onKeyEvent (see PlayerScreen.kt), never via
                    // BackHandler - confirmed on real hardware that
                    // BackHandler/predictive back silently drops every other
                    // invocation, which is exactly why PlayerScreen doesn't
                    // rely on it (same reason WithRail's Back handling in
                    // SideRail.kt uses raw onKeyEvent too).
                    val item = currentScreen.item
                    val params = remember(item) { item.toPlayerParams(api, channelDb, camera) }
                    // Up/down channel-cycling always cycles through favorites
                    // specifically (not whatever list you arrived from), per
                    // the user's request - a no-op if the current channel
                    // isn't one, there's nothing to cycle to, or this isn't
                    // live content at all.
                    val favoriteIndex = (item as? PlayableItem.Live)?.let { live ->
                        favorites.indexOfFirst { it.streamId == live.channel.streamId }
                    } ?: -1

                    // ONE screen for live, in two modes (see PlayerScreen's
                    // `reduced` doc): the same PlayerScreen instance - and so
                    // the same video view - stays mounted whether it's full
                    // screen or shrunk into the guide's top-left slot, so
                    // switching is a resize, not a screen swap.
                    val reduced = currentScreen.viewMode == PlayerViewMode.ReducedWithGuide && item is PlayableItem.Live
                    // Movies and episodes remember where you are (WatchHistory).
                    val watchKey: Pair<String, Int>? = when (item) {
                        is PlayableItem.Vod -> WatchHistory.MOVIE to item.movie.streamId
                        is PlayableItem.Episode -> WatchHistory.EPISODE to item.episode.episodeId
                        else -> null
                    }
                    val resumeAt = remember(item) {
                        if ((item as? PlayableItem.Vod)?.fromStart == true) 0L
                        else watchKey?.let { (kind, id) -> WatchHistory.resumePositionMs(kind, id) } ?: 0L
                    }
                    // The episode after this one in the series, if any.
                    val nextEpisode = (item as? PlayableItem.Episode)?.let { ep ->
                        val index = ep.playlist.indexOfFirst { it.episodeId == ep.episode.episodeId }
                        if (index >= 0) ep.playlist.getOrNull(index + 1) else null
                    }
                    PlayerScreen(
                        title = params.title,
                        iconUrl = params.iconUrl,
                        streamUrl = params.streamUrl,
                        contentId = params.contentId,
                        isLive = params.isLive,
                        channelDb = channelDb,
                        // Playing a channel from a category not synced yet
                        // (e.g. browsed to, not a favorite) asks for its
                        // guide in the background; rate-limited so zapping
                        // through categories is one download, not many.
                        ensureEpg = {
                            (item as? PlayableItem.Live)?.let { live ->
                                epgSync.refreshIfStale(listOf(live.channel), minGapMillis = 5 * 60 * 1000L)
                            } ?: false
                        },
                        subtitle = params.subtitle,
                        loadDetails = params.loadDetails,
                        onSelectRail = onSelectRail,
                        hasSettingsAlert = availableUpdate != null,
                        onChannelChange = { direction ->
                            if (params.isLive && favorites.isNotEmpty() && favoriteIndex >= 0) {
                                val nextIndex = (favoriteIndex + direction + favorites.size) % favorites.size
                                screen = Screen.NowPlaying(
                                    PlayableItem.Live(favorites[nextIndex]),
                                    returnTo = currentScreen.returnTo
                                )
                            }
                        },
                        livePlaybackHolder = if (params.isLive) livePlaybackHolder else null,
                        onReduceToGuide = {
                            screen = Screen.NowPlaying(item, returnTo = currentScreen.returnTo, viewMode = PlayerViewMode.ReducedWithGuide)
                        },
                        reduced = reduced,
                        guideRecording = if (params.isLive) guideRecording else null,
                        onExitApp = onExitApp,
                        resumePositionMs = resumeAt,
                        onProgress = { position, duration ->
                            watchKey?.let { (kind, id) -> WatchHistory.save(kind, id, position, duration) }
                        },
                        onEnded = {
                            watchKey?.let { (kind, id) -> WatchHistory.markWatched(kind, id, 0L) }
                        },
                        nextUpLabel = nextEpisode?.let { next ->
                            "S${next.season} E${next.episodeNum}" + if (next.title.isNotBlank()) " · ${TitleFormat.clean(next.title)}" else ""
                        },
                        onPlayNext = {
                            val ep = item as? PlayableItem.Episode
                            if (ep != null && nextEpisode != null) {
                                screen = Screen.NowPlaying(ep.copy(episode = nextEpisode), returnTo = currentScreen.returnTo)
                            }
                        },
                        guideContent = {
                            if (item is PlayableItem.Live) {
                                FavoritesScreen(
                                    favorites = favorites,
                                    epgWindows = epgWindows,
                                    tunedStreamId = lastWatchedStreamId,
                                    streamUrlFor = { id -> if (DoorbellChannel.isDoorbell(id)) DoorbellChannel.rtspUrl(camera) else epgApi.liveStreamUrl(id) },
                                    onPlay = { },
                                    onRemove = toggleFavorite,
                                    mode = GuideMode.Embedded,
                                    recording = guideRecording,
                                    onRecordShow = { channel, minutes ->
                                        guideRecording.pendingMinutes = minutes
                                        screen = Screen.NowPlaying(
                                            PlayableItem.Live(channel),
                                            returnTo = currentScreen.returnTo,
                                            viewMode = PlayerViewMode.ReducedWithGuide
                                        )
                                    },
                                    tunedChannel = item.channel,
                                    onChannelTuned = { channel ->
                                        screen = Screen.NowPlaying(
                                            PlayableItem.Live(channel),
                                            returnTo = currentScreen.returnTo,
                                            viewMode = PlayerViewMode.ReducedWithGuide
                                        )
                                    },
                                    onExpand = {
                                        screen = Screen.NowPlaying(item, returnTo = currentScreen.returnTo, viewMode = PlayerViewMode.Fullscreen)
                                    }
                                )
                            }
                        }
                    )
                }
            }
            // Only for the automatic refresh; "Refresh list now" has its
            // own progress card in Settings.
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.End
            ) {
                // Live channel dropped: reconnecting / gave up (LivePlaybackHolder).
                ConnectionNotice(livePlaybackHolder.connection)
                if (autoRefreshing && listRefreshStep == null) {
                    AutoRefreshNotice()
                }
            }
            lovedAskingName?.let { (kind, title, id) ->
                LovedNameDialog(
                    initial = "",
                    onSave = { name ->
                        lovedAskingName = null
                        sendLoved(kind, title, id, loved = true, newName = name)
                    },
                    onCancel = { lovedAskingName = null }
                )
            }
            if (showExitConfirm) {
                ExitConfirmDialog(
                    onStay = { showExitConfirm = false },
                    onExit = exitNow
                )
            }
            }
          }
        }
    }
}
