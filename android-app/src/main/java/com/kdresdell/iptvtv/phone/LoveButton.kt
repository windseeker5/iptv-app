package com.kdresdell.iptvtv.phone

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// The heart: empty until you love the title, filled in the app's green
// after. The first press asks the name friends will see (once). See
// FriendsLoved for where it goes.
@Composable
fun LoveButton(
    kind: String,
    title: String,
    tmdb: Int,
    login: ProviderCredentials,
    modifier: Modifier = Modifier,
    idleTint: Color = MaterialTheme.colorScheme.onSurface
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loved = FriendsLoved.isLoved(kind, title)
    var askingName by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun send(newName: String?) {
        busy = true
        scope.launch {
            try {
                FriendsLoved.setLoved(login, kind, title, tmdb, !loved, newName)
            } catch (e: FriendsLoved.LovedException) {
                Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    IconButton(
        onClick = {
            if (busy) return@IconButton
            if (!loved && FriendsLoved.name.isBlank()) askingName = true else send(null)
        },
        modifier = modifier
    ) {
        Icon(
            if (loved) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = if (loved) "Loved it (tap to undo)" else "Love it",
            tint = if (loved) MaterialTheme.colorScheme.primary else idleTint
        )
    }

    if (askingName) {
        LovedNameDialog(
            onSave = { entered ->
                askingName = false
                send(entered)
            },
            onDismiss = { askingName = false }
        )
    }
}

// "Loved by Jerome, Luc" under a title, in the app's green. Nothing when
// nobody else loved it (your own filled heart already says you did).
@Composable
fun LovedByLine(kind: String, title: String, tmdb: Int, modifier: Modifier = Modifier) {
    val names = FriendsLoved.lovedBy(kind, title, tmdb)
    if (names.isEmpty()) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Favorite, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
        Text(
            text = "Loved by $names",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LovedNameDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val canSave = text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What name should your friends see?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Shown under what you love, in your friends' Discover. Asked once.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(30) },
                    placeholder = { Text("Your first name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (canSave) onSave(text.trim()) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }, enabled = canSave) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}
