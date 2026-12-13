package com.kdresdell.iptvtv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.kdresdell.iptvtv.theme.FocusDefaults
import com.kdresdell.iptvtv.theme.LocalAppColors

// Asked once, the first time someone presses "Loved it" (FriendsLoved): the
// name their friends will see under what they loved. Same scrim and title
// look as ExitConfirmDialog. The name box has focus; Down goes to Save.
// Back (Popup's own dismissOnBackPress) or Cancel means "not now": nothing
// is sent.
@Composable
fun LovedNameDialog(
    initial: String,
    onSave: (String) -> Unit,
    onCancel: () -> Unit
) {
    val appColors = LocalAppColors.current
    var value by remember { mutableStateOf(initial) }
    var fieldFocused by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val cleaned = value.trim().replace(Regex("\\s+"), " ").take(24)
    val save = { if (cleaned.isNotEmpty()) onSave(cleaned) }

    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }

    Popup(
        alignment = Alignment.TopCenter,
        onDismissRequest = onCancel,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = false)
    ) {
        // A solid card on a dark scrim: the TV keyboard opens at once and
        // pushes the box up over the busy movie page, which showed through
        // a see-through box.
        // At the top: the Chromecast's keyboard covers the bottom half of
        // the screen and hid Save when the box was centered (real TV, 0.32).
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f)).padding(top = 24.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .width(600.dp)
                    .background(appColors.surfaceContainer, RoundedCornerShape(16.dp))
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                // Compact: it must fit above the TV keyboard (about 300dp).
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "What name should your friends see?",
                    style = MaterialTheme.typography.titleLarge,
                    color = MenuTextColor
                )
                Text(
                    text = "Shown under what you love, in your friends' Discover. Asked once.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val shape = RoundedCornerShape(8.dp)
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .background(appColors.surfaceContainerLow, shape)
                        .border(
                            FocusDefaults.OutlineWidth,
                            if (fieldFocused) appColors.vividAccent else MaterialTheme.colorScheme.border,
                            shape
                        )
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    if (value.isEmpty()) {
                        Text(text = "Your first name", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it.take(40) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(appColors.vividAccent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(fieldFocus)
                            .onFocusChanged { fieldFocused = it.isFocused }
                            // A text field keeps Down for itself (see SettingsField).
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                    runCatching { saveFocus.requestFocus() }.isSuccess
                                } else {
                                    false
                                }
                            }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 4.dp)) {
                    PrimaryActionButton(
                        text = "Save",
                        onClick = save,
                        modifier = Modifier.focusRequester(saveFocus),
                        compact = true
                    )
                    PrimaryActionButton(text = "Cancel", onClick = onCancel, compact = true)
                }
            }
        }
    }
}
