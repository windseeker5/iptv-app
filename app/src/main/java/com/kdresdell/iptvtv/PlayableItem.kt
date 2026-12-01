package com.kdresdell.iptvtv

import java.io.File

// What's currently loaded in the player - unifies live channels, VOD
// movies, and series episodes under one type so MainActivity can have a
// single "now playing" screen instead of three separate ones. That
// unification is what lets switching content (e.g. picking something new
// from the in-player browse overlay) update in place rather than tearing
// down and rebuilding the whole player screen.
sealed class PlayableItem {
    data class Live(val channel: LiveChannel) : PlayableItem()
    // fromStart: "Start over" on the movie page - ignore the saved spot.
    data class Vod(val movie: VodStream, val fromStart: Boolean = false) : PlayableItem()
    // playlist: the whole series' episodes in order, so the player knows
    // which one comes next (auto-play, see PlayerScreen's nextUpLabel).
    data class Episode(
        val episode: SeriesEpisode,
        val seriesName: String,
        val cover: String,
        val playlist: List<SeriesEpisode> = emptyList()
    ) : PlayableItem()
    data class Recording(val file: File) : PlayableItem()
}
