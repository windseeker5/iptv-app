package com.kdresdell.iptvtv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import androidx.tv.material3.Text
import com.kdresdell.iptvtv.theme.FocusDefaults
import com.kdresdell.iptvtv.theme.LocalAppColors
import com.kdresdell.iptvtv.theme.ScreenColors
import com.kdresdell.iptvtv.theme.appCardBorder
import com.kdresdell.iptvtv.theme.appCardGlow
import com.kdresdell.iptvtv.theme.appCardScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// STYLE_GUIDE.md §6.7 - text input, hand-rolled on BasicTextField exactly
// like SearchScreen.kt's SearchField (not the mobile-material3
// OutlinedTextField the previous version of this screen used). That
// mismatch was the real cause of a real bug: OutlinedTextField pulls
// defaults from an ambient mobile Material3 theme this app never provides
// (IptvTvTheme only sets up the tv-material3 one) - only the parts this
// screen explicitly overrode rendered correctly, everything else (like the
// label) fell back to unthemed mobile-Material defaults, unreadable against
// this app's dark background. A field label lives as a separate static
// Text above the field instead of OutlinedTextField's floating label, both
// to sidestep that ambient entirely and to match this app's existing
// pattern (every other labeled control in the app is "label text, then the
// control", not a floating label).
@Composable
private fun SettingsField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    focusRequester: FocusRequester,
    imeAction: ImeAction,
    onImeAction: () -> Unit,
    onDirectionDown: () -> Boolean,
    // Up to the field above. A text field otherwise keeps Up for itself
    // (cursor to start of line), so there was no way back up to the
    // Server URL once you were on Username - real tester report (0.24).
    onDirectionUp: (() -> Boolean)? = null,
    isPassword: Boolean = false
) {
    val appColors = LocalAppColors.current
    var isFocused by remember { mutableStateOf(false) }
    val borderColor = if (isFocused) appColors.vividAccent else MaterialTheme.colorScheme.border
    val fieldShape = RoundedCornerShape(8.dp)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            // Was Title Small (20sp) - cut ~20% to Label Medium (16sp),
            // explicit request.
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(appColors.surfaceContainerLow, fieldShape)
                .border(FocusDefaults.OutlineWidth, borderColor, fieldShape)
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(appColors.vividAccent),
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(imeAction = imeAction),
                keyboardActions = KeyboardActions(
                    onNext = { onImeAction() },
                    onDone = { onImeAction() }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { isFocused = it.isFocused }
                    // Same BasicTextField-swallows-Down issue as
                    // SearchScreen.kt's SearchField - intercepted here and
                    // handed to the caller instead of doing nothing.
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) {
                            false
                        } else if (event.key == Key.DirectionDown) {
                            onDirectionDown()
                        } else if (event.key == Key.DirectionUp) {
                            onDirectionUp?.invoke() ?: false
                        } else {
                            false
                        }
                    }
            )
        }
    }
}

// §5/§6.7 primary "commit" action (Update, Save) - vivid-accent fill when
// focused, outline when not (see colors below) (the
// one "terminal green" used everywhere else - focus rings, progress bars,
// and the player overlay's own play/pause circle, which is the exact
// precedent this reuses: vivid accent fill + black content), not the pastel
// tone-80 swatch a previous pass used, which read as a second, unrelated
// green (or washed-out grey on real hardware). Pill-shaped to match this
// app's existing button-like controls (the search field, the player
// overlay's "OK" hint pill, HistoryPill) rather than the 8dp-corner card
// shape used for content rows - a real button reads as a button, not
// another row.
@Composable
internal fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    // Card silently swallows DirectionDown itself on this hardware (same
    // class of bug as BasicTextField's - see SettingsField.onDirectionDown)
    // - confirmed on real device: plain Down from this button did not move
    // focus to the next item below at all, despite it being visible on
    // screen. onPreviewKeyEvent runs ahead of Card's own key handling, same
    // fix pattern as the text fields above.
    onDirectionDown: (() -> Boolean)? = null,
    // Small pill for inline use (e.g. beside a screen title).
    compact: Boolean = false
) {
    val pillShape = RoundedCornerShape(50)
    val accent = LocalAppColors.current.vividAccent
    Card(
        onClick = onClick,
        modifier = if (onDirectionDown != null) {
            modifier.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                    onDirectionDown()
                } else {
                    false
                }
            }
        } else {
            modifier
        },
        shape = CardDefaults.shape(pillShape),
        scale = appCardScale(),
        // Only the focused button is filled (2026-10-28, user request):
        // with every button solid green, the focused one differed only by a
        // thin inset line and you couldn't tell Save from Refresh. Others
        // are a green outline + green text on the dark background, so the
        // fill visibly jumps from button to button as focus moves.
        colors = CardDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = accent,
            focusedContainerColor = accent,
            focusedContentColor = Color.Black,
            pressedContainerColor = accent,
            pressedContentColor = Color.Black
        ),
        border = CardDefaults.border(
            border = Border(border = BorderStroke(2.dp, accent), shape = pillShape),
            focusedBorder = Border(border = BorderStroke(2.dp, accent), shape = pillShape),
            pressedBorder = Border(border = BorderStroke(2.dp, accent), shape = pillShape)
        ),
        glow = appCardGlow()
    ) {
        Text(
            text = text,
            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            modifier = if (compact) Modifier.padding(horizontal = 18.dp, vertical = 6.dp) else Modifier.padding(horizontal = 28.dp, vertical = 14.dp)
        )
    }
}

// On/off row for the Recording section - a Card rather than a native
// Switch - a real tv.material3.Switch thumb/track, not a recolored Card.
// Explicit user request (2026-09-17): the card flipping its whole
// background between accent-green and neutral on toggle read as unclear -
// a switch makes on/off legible from the thumb position and track color
// alone, while the row itself stays the same neutral surface always.
@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    // See PrimaryActionButton.onDirectionDown - same real-device bug.
    onDirectionDown: (() -> Boolean)? = null
) {
    val shape = RoundedCornerShape(8.dp)
    val accent = LocalAppColors.current.vividAccent
    val appColors = LocalAppColors.current
    Card(
        onClick = onToggle,
        modifier = (if (onDirectionDown != null) {
            modifier.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                    onDirectionDown()
                } else {
                    false
                }
            }
        } else {
            modifier
        }).fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        scale = appCardScale(),
        colors = CardDefaults.colors(
            containerColor = appColors.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            focusedContainerColor = appColors.surfaceContainerHigh,
            focusedContentColor = MaterialTheme.colorScheme.onSurface
        ),
        border = appCardBorder(shape = shape),
        glow = appCardGlow()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = checked,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = accent,
                    checkedThumbColor = Color.Black,
                    uncheckedTrackColor = appColors.surfaceContainerHighest,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}

// Section headers ("Provider Setup", "App Update", "Error Log") at ~80% of
// the standard Headline Small (34sp -> ~27sp) - explicit request, the full
// headline size read as too heavy for a settings form. Applied uniformly to
// every section header on this screen rather than singling one out, so they
// stay visually consistent with each other.
@Composable
private fun sectionHeaderStyle() = MaterialTheme.typography.headlineSmall.let {
    it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f)
}

@Composable
private fun SectionDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ScreenColors.SectionDivider)
    )
}

// Error log entries are otherwise-inert text, but need to be real focus
// targets - a LazyColumn only auto-scrolls a focused child into view, and
// with no focusable content here at all, Down from Save had nowhere to go
// and the log was simply unreachable by D-pad (confirmed bug, not "no
// errors logged": the section was there, just impossible to scroll to).
@Composable
private fun ErrorLogRow(entry: String) {
    var isFocused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isFocused) LocalAppColors.current.surfaceContainer else Color.Transparent,
                RoundedCornerShape(6.dp)
            )
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = entry,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error
        )
    }
}

// OutlinedTextField swallowed DirectionDown too, same underlying
// BasicTextField issue - see SettingsField's onPreviewKeyEvent above, which
// replaced this. Kept only as the shared 300ms hide-keyboard-after-nav
// delay every Down handler below needs (confirmed on real hardware: the
// newly-focused field/button reopens the software keyboard asynchronously,
// a frame or two after requestFocus(), so hide() has to run after that
// auto-show actually happens or the keyboard wins the race).
private fun CoroutineScope.hideKeyboardAfterNav(keyboardController: SoftwareKeyboardController?) {
    launch {
        delay(300)
        keyboardController?.hide()
    }
}

@Composable
fun SettingsScreen(
    initial: ProviderCredentials,
    onSave: (ProviderCredentials) -> Unit,
    currentVersionName: String = BuildConfig.VERSION_NAME,
    availableUpdate: UpdateInfo? = null,
    onUpdateClick: () -> Unit = {},
    cameraInitial: CameraConfig = CameraConfig(),
    onSaveCamera: (CameraConfig) -> Unit = {},
    // Provider list refresh (same feature as the phone app's "Refresh
    // catalog"). onRefreshList is null on first run - nothing to refresh
    // before there are credentials. listRefreshStep is the current step
    // while a refresh runs, null otherwise.
    lastListRefreshMillis: Long? = null,
    listRefreshStep: ListRefreshProgress? = null,
    listRefreshError: String? = null,
    onRefreshList: (() -> Unit)? = null,
    // Ask JP (JpClient.kt): null on first run, before there's a provider.
    jpClient: JpClient? = null,
    jpName: String? = null,
    onJpNameChange: (String?) -> Unit = {}
) {
    var camEnabled by remember { mutableStateOf(cameraInitial.enabled) }
    var camHost by remember { mutableStateOf(cameraInitial.host) }
    var camUser by remember { mutableStateOf(cameraInitial.username) }
    var camPass by remember { mutableStateOf(cameraInitial.password) }
    var camHd by remember { mutableStateOf(cameraInitial.useHd) }
    var camSaved by remember { mutableStateOf(false) }
    var serverUrl by remember { mutableStateOf(initial.serverUrl) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.password) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    var recordingEnabled by remember { mutableStateOf(RecordingPrefs.isEnabled(context)) }
    var driveCheckMessage by remember { mutableStateOf<String?>(null) }

    // The toggle is a saved preference, not a live sensor - it doesn't know
    // on its own that a drive was unplugged since the last time someone
    // touched it. Confirmed as a real bug on real hardware (2026-09-17):
    // pulling the drive left this screen still showing "On" until the user
    // noticed and toggled it off themselves. Re-checking here, once per
    // visit to this screen, means the worst case is a stale "On" for the
    // time between visits, not indefinitely.
    LaunchedEffect(Unit) {
        if (recordingEnabled && !RecordingStorage.isDriveAvailable(context)) {
            RecordingPrefs.setEnabled(context, false)
            recordingEnabled = false
            driveCheckMessage = "Recording was turned off - the USB drive is no longer connected."
        }
    }

    val updateFocus = remember { FocusRequester() }
    val serverUrlFocus = remember { FocusRequester() }
    val usernameFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val refreshListFocus = remember { FocusRequester() }
    val recordingToggleFocus = remember { FocusRequester() }
    val camToggleFocus = remember { FocusRequester() }
    val camHostFocus = remember { FocusRequester() }
    val camUserFocus = remember { FocusRequester() }
    val camPassFocus = remember { FocusRequester() }
    val camHdFocus = remember { FocusRequester() }
    val camSaveFocus = remember { FocusRequester() }
    val jpFocus = remember { FocusRequester() }
    // Connecting to JP: the code on screen, until someone types it on
    // omt.dresdell.com/pair (checked every 3 s) or it runs out (10 min).
    var jpPairing by remember { mutableStateOf<JpPairing?>(null) }
    var jpExpired by remember { mutableStateOf(false) }
    var jpError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(jpPairing) {
        val pairing = jpPairing ?: return@LaunchedEffect
        while (true) {
            delay(3000)
            when (val status = runCatching { jpClient?.pollPairing(pairing.poll) }.getOrNull()) {
                is JpPairStatus.Connected -> {
                    jpPairing = null
                    onJpNameChange(status.name)
                    return@LaunchedEffect
                }
                JpPairStatus.Expired -> {
                    jpPairing = null
                    jpExpired = true
                    return@LaunchedEffect
                }
                else -> Unit // waiting, or no network for a moment: ask again
            }
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    // Provider Setup is first on screen now (Update moved below it - see
    // the LazyColumn body), so initial focus always goes to the first
    // provider field regardless of whether an update is available. Update,
    // when present, is reached the same way the error log rows are: normal
    // Down-navigation from Save, not a separate initial-focus branch.
    LaunchedEffect(Unit) {
        serverUrlFocus.requestFocus()
        delay(300)
        keyboardController?.hide()
        listState.scrollToItem(0)
    }

    // LazyColumn (not Column + verticalScroll) so a focused item - the
    // whole point of the ErrorLogRow fix above - actually gets scrolled
    // into view; verticalScroll has no such behavior on its own. Matches
    // the list pattern already used elsewhere (CategoryListScreen.kt,
    // ChannelListScreen.kt) rather than inventing a different one here.
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 48.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            // 1. Provider - first on screen. This is a settings form
            // someone opens to actually change something; a passive
            // "you're up to date" status doesn't belong ahead of it, and an
            // available update is an action, not routine status, so it
            // moved below (see the end of this list) - both explicit
            // requests.
            Text(text = "Provider Setup", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
        }
        item {
            SettingsField(
                label = "Server URL (e.g. http://host:port)",
                value = serverUrl,
                onValueChange = { serverUrl = it },
                focusRequester = serverUrlFocus,
                imeAction = ImeAction.Next,
                onImeAction = { usernameFocus.requestFocus() },
                onDirectionDown = {
                    usernameFocus.requestFocus()
                    coroutineScope.hideKeyboardAfterNav(keyboardController)
                    true
                }
            )
        }
        item {
            SettingsField(
                label = "Username",
                value = username,
                onValueChange = { username = it },
                focusRequester = usernameFocus,
                imeAction = ImeAction.Next,
                onImeAction = { passwordFocus.requestFocus() },
                onDirectionUp = {
                    serverUrlFocus.requestFocus()
                    coroutineScope.hideKeyboardAfterNav(keyboardController)
                    true
                },
                onDirectionDown = {
                    passwordFocus.requestFocus()
                    coroutineScope.hideKeyboardAfterNav(keyboardController)
                    true
                }
            )
        }
        item {
            SettingsField(
                label = "Password",
                value = password,
                onValueChange = { password = it },
                focusRequester = passwordFocus,
                imeAction = ImeAction.Done,
                onImeAction = {
                    keyboardController?.hide()
                    saveFocus.requestFocus()
                },
                onDirectionUp = {
                    usernameFocus.requestFocus()
                    coroutineScope.hideKeyboardAfterNav(keyboardController)
                    true
                },
                onDirectionDown = {
                    saveFocus.requestFocus()
                    coroutineScope.hideKeyboardAfterNav(keyboardController)
                    true
                },
                isPassword = true
            )
        }
        item {
            PrimaryActionButton(
                text = "Save",
                onClick = { onSave(ProviderCredentials(serverUrl.filterNot { it.isWhitespace() }, username.trim(), password)) },
                modifier = Modifier.focusRequester(saveFocus),
                onDirectionDown = {
                    when {
                        onRefreshList != null -> refreshListFocus.requestFocus()
                        jpClient != null -> jpFocus.requestFocus()
                        else -> recordingToggleFocus.requestFocus()
                    }
                    true
                }
            )
        }

        // 1b. Provider list - force a fresh download of the channel, movie
        // and series lists (normally refreshed once a day in the background,
        // see CatalogRefresher) and show when that last happened. Explicit
        // request, copied from the phone app. Sits under Provider Setup,
        // before Recording.
        if (onRefreshList != null) {
            item { SectionDivider() }
            item {
                Text(text = "Provider list", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
            }
            item {
                val refreshFormat = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }
                Text(
                    text = "Last updated: " + (lastListRefreshMillis?.let { refreshFormat.format(Date(it)) } ?: "unknown"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                PrimaryActionButton(
                    text = if (listRefreshStep != null) "Refreshing..." else "Refresh list now",
                    onClick = { if (listRefreshStep == null) onRefreshList() },
                    modifier = Modifier.focusRequester(refreshListFocus),
                    onDirectionDown = {
                        if (jpClient != null) jpFocus.requestFocus() else recordingToggleFocus.requestFocus()
                        true
                    }
                )
            }
            if (listRefreshStep != null) {
                item { ListRefreshProgressCard(listRefreshStep) }
            } else if (listRefreshError != null) {
                item {
                    Text(
                        text = "Couldn't update the list: $listRefreshError",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 1c. JP - ask JP from Search ("JP where's the game?"). Connecting
        // takes a code typed on omt.dresdell.com/pair from a phone, so nobody
        // types a password with the remote.
        if (jpClient != null) {
            item { SectionDivider() }
            item {
                Text(text = "JP", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
            }
            item {
                Text(
                    text = if (jpName != null) {
                        "Connected as $jpName. In Search, start with “JP” to ask a question, like “JP where's the Océanic game?”"
                    } else {
                        "Ask JP from Search: start your search with “JP”, like “JP where's the Océanic game?” First, connect this TV to your OMT account."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val pairing = jpPairing
            item {
                PrimaryActionButton(
                    text = when {
                        jpName != null -> "Disconnect"
                        pairing != null -> "Cancel"
                        jpExpired -> "The code ran out: get a new one"
                        else -> "Connect JP"
                    },
                    onClick = {
                        jpError = null
                        when {
                            jpName != null -> {
                                jpClient.disconnect()
                                onJpNameChange(null)
                            }
                            pairing != null -> jpPairing = null
                            else -> coroutineScope.launch {
                                jpExpired = false
                                jpPairing = try {
                                    jpClient.startPairing("KD.tv on ${android.os.Build.MODEL}")
                                } catch (e: Exception) {
                                    jpError = "Couldn't reach omt.dresdell.com: ${e.message ?: e.javaClass.simpleName}"
                                    null
                                }
                            }
                        }
                    },
                    modifier = Modifier.focusRequester(jpFocus),
                    onDirectionDown = {
                        recordingToggleFocus.requestFocus()
                        true
                    }
                )
            }
            // Under the button, not above it: an item added above would shift
            // the focused button in the list and drop focus (the rail opened).
            if (pairing != null) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(LocalAppColors.current.surfaceContainer, RoundedCornerShape(8.dp))
                            .border(1.dp, MaterialTheme.colorScheme.border, RoundedCornerShape(8.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "On your phone or computer, go to ${pairing.url} and type this code:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = pairing.code.chunked(3).joinToString(" "),
                            style = MaterialTheme.typography.displaySmall,
                            color = LocalAppColors.current.vividAccent
                        )
                        Text(
                            text = "Waiting for the code… it works for 10 minutes.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (jpError != null) {
                item {
                    Text(text = jpError.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        // 2. Recording - off by default (see RecordingPrefs); most Google TV
        // boxes have no storage attached for it, so this stays an explicit
        // opt-in rather than something that silently fails for everyone
        // without a drive. Enabling it re-checks for a writable drive every
        // time (RecordingStorage.isDriveAvailable) rather than trusting a
        // stale toggle - a drive that was there yesterday may not be today.
        item { SectionDivider() }
        item {
            Text(text = "Recording", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
        }
        item {
            ToggleRow(
                label = "Enable recording",
                checked = recordingEnabled,
                onToggle = {
                    if (recordingEnabled) {
                        RecordingPrefs.setEnabled(context, false)
                        recordingEnabled = false
                        driveCheckMessage = null
                    } else if (RecordingStorage.isDriveAvailable(context)) {
                        RecordingPrefs.setEnabled(context, true)
                        recordingEnabled = true
                        driveCheckMessage = null
                    } else {
                        driveCheckMessage = "No writable USB drive found - see the setup steps below, then try again."
                    }
                },
                modifier = Modifier.focusRequester(recordingToggleFocus),
                onDirectionDown = {
                    camToggleFocus.requestFocus()
                    true
                }
            )
        }
        if (driveCheckMessage != null) {
            item {
                Text(
                    text = driveCheckMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        // Setup steps only matter before enabling - once recording is
        // actually on and working, they're just clutter. Explicit user
        // request (2026-09-17).
        if (!recordingEnabled) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LocalAppColors.current.surfaceContainer, RoundedCornerShape(8.dp))
                        .border(1.dp, MaterialTheme.colorScheme.border, RoundedCornerShape(8.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Setup",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "1. Connect a USB SSD or flash drive to your TV or streaming box.\n" +
                            "2. If it's an SSD, plug it into a powered USB-C hub, not directly into the TV - most TVs' own USB ports can't supply enough power to keep an SSD running.\n" +
                            "3. Turn on Enable recording above. Recording (long-press OK on a live channel, and the Recordings section in My Librairie) only appears once a drive is confirmed.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 3. Doorbell camera - optional and private to this device. Left
        // blank, nothing appears anywhere; filled in, a "Doorbell" channel
        // is added at the end of Favorites (see DoorbellChannel). Stored
        // only in this TV's preferences, never in the app itself. Off by
        // default; the switch reveals the fields below it (accordion). Sits after Recording, per request.
        item { SectionDivider() }
        item {
            Text(text = "Doorbell camera", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
        }
        item {
            ToggleRow(
                label = "Enable doorbell camera",
                checked = camEnabled,
                onToggle = {
                    camEnabled = !camEnabled
                    camSaved = false
                    // Switching off takes effect at once - the channel
                    // leaves Favorites without needing a Save.
                    if (!camEnabled) {
                        onSaveCamera(CameraConfig(false, camHost.trim(), camUser.trim(), camPass, camHd))
                    }
                },
                modifier = Modifier.focusRequester(camToggleFocus),
                onDirectionDown = {
                    if (camEnabled) { camHostFocus.requestFocus(); true } else { if (availableUpdate != null) { updateFocus.requestFocus(); true } else false }
                }
            )
        }
        if (camEnabled) {
            item {
                SettingsField(
                    label = "Camera address (e.g. 192.168.1.174)",
                    value = camHost,
                    onValueChange = { camHost = it; camSaved = false },
                    focusRequester = camHostFocus,
                    imeAction = ImeAction.Next,
                    onImeAction = { camUserFocus.requestFocus() },
                    onDirectionUp = {
                        camToggleFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    },
                    onDirectionDown = {
                        camUserFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    }
                )
            }
            item {
                SettingsField(
                    label = "Camera username",
                    value = camUser,
                    onValueChange = { camUser = it; camSaved = false },
                    focusRequester = camUserFocus,
                    imeAction = ImeAction.Next,
                    onImeAction = { camPassFocus.requestFocus() },
                    onDirectionUp = {
                        camHostFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    },
                    onDirectionDown = {
                        camPassFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    }
                )
            }
            item {
                SettingsField(
                    label = "Camera password",
                    value = camPass,
                    onValueChange = { camPass = it; camSaved = false },
                    focusRequester = camPassFocus,
                    imeAction = ImeAction.Done,
                    onImeAction = {
                        keyboardController?.hide()
                        camHdFocus.requestFocus()
                    },
                    onDirectionUp = {
                        camUserFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    },
                    onDirectionDown = {
                        camHdFocus.requestFocus()
                        coroutineScope.hideKeyboardAfterNav(keyboardController)
                        true
                    },
                    isPassword = true
                )
            }
            item {
                ToggleRow(
                    label = "HD stream (sharper, needs a stronger connection)",
                    checked = camHd,
                    onToggle = { camHd = !camHd; camSaved = false },
                    modifier = Modifier.focusRequester(camHdFocus)
                )
            }
            item {
                PrimaryActionButton(
                    text = "Save doorbell",
                    onClick = {
                        onSaveCamera(CameraConfig(true, camHost.trim(), camUser.trim(), camPass, camHd))
                        camSaved = true
                    },
                    modifier = Modifier.focusRequester(camSaveFocus),
                    onDirectionDown = {
                        if (availableUpdate != null) { updateFocus.requestFocus(); true } else false
                    }
                )
            }
        }
        if (camSaved && camEnabled) {
            item {
                Text(
                    text = "Saved - the Doorbell channel is now last in your Favorites.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 4. App Update - moved below Provider Setup (was above it) and,
        // like the error log below, only rendered at all when there's
        // something to act on: no more permanent "Up to date" status line
        // cluttering the screen when there's nothing to do. Reachable the
        // same way the error log is - plain Down-navigation from Save, no
        // special-cased initial focus needed since Card (unlike the text
        // fields) doesn't swallow Down.
        if (availableUpdate != null) {
            item { SectionDivider() }
            item {
                Text(text = "App Update", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
            }
            item {
                Text(text = "Version $currentVersionName", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                // §6.7: passive callout, plain gray outline - not green,
                // since green is reserved for focus/action.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LocalAppColors.current.surfaceContainer, RoundedCornerShape(8.dp))
                        .border(1.dp, MaterialTheme.colorScheme.border, RoundedCornerShape(8.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "What's new in ${availableUpdate.versionName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = availableUpdate.notes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                PrimaryActionButton(
                    text = "Update to ${availableUpdate.versionName}",
                    onClick = onUpdateClick,
                    modifier = Modifier.focusRequester(updateFocus)
                )
            }
        }

        // 5. Error log (prototype-stage debugging - no adb/logcat access for
        // the people actually testing this on real TVs). Section - divider,
        // header, and all - only exists when there's actually something to
        // show: an empty "Error Log / No errors logged" state had nothing
        // focusable below Save, so Down had nowhere to go and the section
        // was structurally unreachable (confirmed bug, not "no errors").
        // Saved to a file since 0.20 (AppLog.kt), and also holds playback
        // health notes (PlaybackHealth.kt), hence "Log", not "Error Log". As of an earlier pass,
        // most of the app's actual error paths (XtreamApi network/parsing
        // failures surfaced through MainActivity.kt's LoadState.Error
        // branches, corrupt local favorites/saved-VOD data) now actually
        // report here - previously only update-check and recording failures
        // did, which is the real reason this so often looked suspiciously
        // empty.
        if (AppLog.entries.isNotEmpty()) {
            item { SectionDivider() }
            item {
                // Standard M3 error tone - never green, so this never reads
                // as "green = good".
                Text(text = "Log", style = sectionHeaderStyle(), color = MaterialTheme.colorScheme.onSurface)
            }
            items(AppLog.entries) { entry ->
                ErrorLogRow(entry)
            }
        }
        item { SectionDivider() }
        item {
            // Passive status, always last - explicit user request so a
            // screenshot/photo of this screen always answers "which version
            // is this" without having to ask.
            Text(
                text = "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
