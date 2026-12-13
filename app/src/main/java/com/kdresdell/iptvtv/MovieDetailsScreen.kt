package com.kdresdell.iptvtv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.kdresdell.iptvtv.theme.LocalAppColors

// The movie page (0.25). Clicking a movie anywhere (Search, My Librairie,
// What's New) used to start playing it straight away; now it opens this
// page first, like Google TV / Netflix / Plex: look, then decide. Long-press
// "add to My Librairie" still works on the lists; this page just makes it
// visible.
//
// Layout follows the Google TV details-page pattern: the movie's backdrop
// full-bleed behind everything, darkened on the left and bottom so the
// text stays readable, poster + info on the left, one row of actions with
// the main one (Play / Resume) focused on open. Everything from the
// provider's get_vod_info is optional; a missing field is just left out.
//
// Back follows the app's navigation rule (opens the side menu, same as the
// series page) - see [[navigation_model_spec]].
@Composable
fun MovieDetailsScreen(
    movie: VodStream,
    state: LoadState<VodDetails>,
    isSaved: Boolean,
    onPlay: () -> Unit,
    onStartOver: () -> Unit,
    onToggleSaved: () -> Unit,
    // FriendsLoved: whether this TV loved it, who else did ("" = nobody),
    // and a failed press's message.
    isLoved: Boolean = false,
    lovedBy: String = "",
    lovedMessage: String? = null,
    onToggleLoved: () -> Unit = {}
) {
    val context = LocalContext.current
    val background = MaterialTheme.colorScheme.background
    val onBackground = MaterialTheme.colorScheme.onBackground
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val details = (state as? LoadState.Success)?.data
    val playFocus = remember { FocusRequester() }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            playFocus.requestFocus()
        } catch (e: IllegalStateException) {
            // Not laid out yet - focus stays where Compose puts it.
        }
    }

    val watch = WatchHistory.get(WatchHistory.MOVIE, movie.streamId)
    val resumeAt = WatchHistory.resumePositionMs(WatchHistory.MOVIE, movie.streamId)
    val canResume = resumeAt > 0 && watch != null

    Box(modifier = Modifier.fillMaxSize().background(background)) {
        // Backdrop, right-aligned so the darkened left side holds the text.
        val backdrop = details?.backdrop.orEmpty()
        if (backdrop.isNotBlank()) {
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(
                        0f to background,
                        0.45f to background.copy(alpha = 0.85f),
                        1f to Color.Transparent
                    )
                )
            )
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0.5f to Color.Transparent, 1f to background)
                )
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(220.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(LocalAppColors.current.surfaceContainer)
            ) {
                AsyncImage(
                    model = movie.streamIcon,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).padding(end = 120.dp)
            ) {
                Text(
                    text = TitleFormat.clean(movie.name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val year = details?.releaseYear?.takeIf { it.isNotBlank() }
                    ?: movie.releaseYear.takeIf { it > 0 }?.toString()
                val meta = listOfNotNull(
                    year,
                    details?.duration?.takeIf { it.isNotBlank() },
                    details?.genre?.takeIf { it.isNotBlank() },
                    details?.rating?.takeIf { it.isNotBlank() }?.let { "★ $it" },
                    if (watch?.watched == true) "✓ Watched" else null
                ).joinToString("   ·   ")
                if (meta.isNotBlank()) {
                    Text(text = meta, style = MaterialTheme.typography.labelLarge, color = onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                if (lovedBy.isNotBlank()) {
                    LovedByLine(lovedBy)
                }

                if (canResume && watch != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        WatchProgressBar(watch.fraction, modifier = Modifier.width(240.dp))
                        val leftMin = ((watch.durationMs - watch.positionMs) / 60_000L).coerceAtLeast(1)
                        Text(text = "$leftMin min left", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                    }
                }

                when {
                    details?.description?.isNotBlank() == true -> Text(
                        text = details.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = onBackground,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                    state is LoadState.Loading -> Text(text = "Loading details...", style = MaterialTheme.typography.bodyMedium, color = onSurfaceVariant)
                    else -> {}
                }

                details?.director?.takeIf { it.isNotBlank() }?.let {
                    Text(text = "Director: $it", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                details?.cast?.takeIf { it.isNotBlank() }?.let {
                    Text(text = "Cast: $it", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }

                // Up to five buttons (Resume, Start over, Trailer, My Librairie,
                // Loved it) don't fit beside the poster: the row slides
                // sideways with focus instead of squeezing the labels onto two
                // lines. The padding keeps a focused button's scale-up from
                // being clipped by the scrolling row.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = 8.dp, horizontal = 6.dp)
                ) {
                    PrimaryActionButton(
                        text = if (canResume) "▶  Resume" else "▶  Play",
                        onClick = onPlay,
                        modifier = Modifier.focusRequester(playFocus)
                    )
                    if (canResume) {
                        PrimaryActionButton(text = "Start over", onClick = onStartOver)
                    }
                    val trailer = details?.trailer.orEmpty()
                    if (trailer.isNotBlank()) {
                        PrimaryActionButton(
                            text = "Trailer",
                            onClick = {
                                message = if (openYoutubeTrailer(context, trailer)) null
                                else "No app on this TV can play YouTube trailers. Install YouTube to watch them."
                            }
                        )
                    }
                    PrimaryActionButton(
                        text = if (isSaved) "✓  In My Librairie" else "+  My Librairie",
                        onClick = onToggleSaved
                    )
                    LoveButton(
                        isLoved = isLoved,
                        onClick = onToggleLoved,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                (lovedMessage ?: message)?.let {
                    Text(text = it, style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                }
            }
        }
    }
}

// "Loved by Jerome, Luc" with a small heart, on the movie and series pages.
@Composable
fun LovedByLine(names: String, modifier: Modifier = Modifier) {
    val accent = LocalAppColors.current.vividAccent
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        androidx.tv.material3.Icon(
            imageVector = com.kdresdell.iptvtv.theme.RailIcons.Heart,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp)
        )
        Text(text = "Loved by $names", style = MaterialTheme.typography.labelLarge, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Opens the trailer in the TV's YouTube app. Tries the Android TV YouTube
// app first (Google TV, TELUS and most boxes), then any app that opens
// YouTube links (Fire TV's YouTube, a browser). False when nothing can.
//
// finish_on_ended is what makes YouTube open its bare StandalonePlayer
// instead of its whole app: Back returns straight here and it closes on
// its own when the trailer ends. Without it, a YouTube already running
// opened in its home screen and Back stayed inside YouTube (verified on
// the Chromecast, 2026-11-30).
fun openYoutubeTrailer(context: Context, videoId: String): Boolean {
    val url = Uri.parse("https://www.youtube.com/watch?v=$videoId")
    fun view() = Intent(Intent.ACTION_VIEW, url)
        .putExtra("finish_on_ended", true)
        .putExtra("force_fullscreen", true)
    val tries = listOf(
        view().setPackage("com.google.android.youtube.tv"),
        view()
    )
    for (intent in tries) {
        try {
            context.startActivity(intent)
            return true
        } catch (e: ActivityNotFoundException) {
            // Try the next one.
        }
    }
    AppLog.log("Trailer: no app can open YouTube links")
    return false
}
