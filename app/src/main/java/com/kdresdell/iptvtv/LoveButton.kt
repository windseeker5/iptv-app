package com.kdresdell.iptvtv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import com.kdresdell.iptvtv.theme.LocalAppColors
import com.kdresdell.iptvtv.theme.RailIcons
import com.kdresdell.iptvtv.theme.appCardGlow
import com.kdresdell.iptvtv.theme.appCardScale

// "Loved it" (FriendsLoved) as a round heart button, like the thumbs on the
// Netflix and Google TV details pages: an empty heart before, a filled green
// heart once loved. Ken's call on 0.32's text pill: "it looks like all the
// other buttons, it's confusing". So no outline, no label: a soft round
// surface that only turns green when focused, like the other buttons do.
@Composable
fun LoveButton(
    isLoved: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    // See PrimaryActionButton.onDirectionDown: a Card swallows Down on the Chromecast.
    onDirectionDown: (() -> Boolean)? = null
) {
    val accent = LocalAppColors.current.vividAccent
    Card(
        onClick = onClick,
        modifier = modifier
            .size(size)
            .then(
                if (onDirectionDown == null) Modifier else Modifier.onPreviewKeyEvent { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && onDirectionDown()
                }
            ),
        shape = CardDefaults.shape(CircleShape),
        scale = appCardScale(),
        colors = CardDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.14f),
            contentColor = if (isLoved) accent else Color.White,
            focusedContainerColor = accent,
            focusedContentColor = Color.Black,
            pressedContainerColor = accent,
            pressedContentColor = Color.Black
        ),
        // No outline: Card's default focused border is a rounded square,
        // which drew a square frame around the round button (real TV).
        border = CardDefaults.border(
            border = Border.None,
            focusedBorder = Border.None,
            pressedBorder = Border.None
        ),
        glow = appCardGlow()
    ) {
        Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = if (isLoved) RailIcons.Heart else RailIcons.HeartOutline,
                contentDescription = if (isLoved) "Loved it" else "Love it",
                modifier = Modifier.size(size * 0.5f)
            )
        }
    }
}
