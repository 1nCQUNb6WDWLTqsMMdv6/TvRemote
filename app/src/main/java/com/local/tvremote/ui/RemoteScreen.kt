package com.local.tvremote.ui

import android.app.Activity
import android.content.ContextWrapper
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsInputHdmi
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.tvremote.model.AppShortcut
import com.local.tvremote.model.GatewayStatus
import com.local.tvremote.model.LgInput
import com.local.tvremote.model.TvTarget

@Composable
fun RemoteScreen(
    target: TvTarget,
    onSelectTarget: (TvTarget) -> Unit,
    connectionStatus: String,
    shortcuts: List<AppShortcut>,
    gatewayStatus: GatewayStatus,
    requireConfirmOnGetflix: Boolean,
    tclNeedsRestart: Boolean,
    showLgInputDialog: Boolean,
    lgInputs: List<LgInput>,
    lgInputsLoading: Boolean,
    onOpenSettings: () -> Unit,
    onReconnect: () -> Unit,
    onWakeOnLan: () -> Unit,
    onRestartTcl: () -> Unit,
    onConfirmTclRestarted: () -> Unit,
    onPower: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onSelect: () -> Unit,
    onBack: () -> Unit,
    onInput: () -> Unit,
    onDismissLgInputDialog: () -> Unit,
    onSelectLgInput: (LgInput) -> Unit,
    onHome: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onMute: () -> Unit,
    onRewind: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onFastForward: () -> Unit,
    onSendText: (String) -> Unit,
    onLaunchApp: (AppShortcut) -> Unit,
    onCaptions: () -> Unit = {}
) {
    val view = LocalView.current
    LaunchedEffect(Unit) {
        var ctx = view.context
        while (ctx is ContextWrapper && ctx !is Activity) {
            ctx = ctx.baseContext
        }
        @Suppress("DEPRECATION")
        (ctx as? Activity)?.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
    }

    fun tap(action: () -> Unit) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        action()
    }

    val scrollState = rememberScrollState()
    var textInput by remember { mutableStateOf("") }
    var textFieldFocused by remember { mutableStateOf(false) }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)

    LaunchedEffect(imeBottom, scrollState.maxValue, textFieldFocused) {
        if (textFieldFocused && imeBottom > 0) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    val statusDotColor = when {
        connectionStatus.contains("Connected", ignoreCase = true) -> Color(0xFF22C55E)
        connectionStatus.contains("Connecting", ignoreCase = true) ||
            connectionStatus.contains("reconnecting", ignoreCase = true) ||
            connectionStatus.contains("Approve", ignoreCase = true) ||
            connectionStatus.contains("Enter", ignoreCase = true) -> Color(0xFFF59E0B)
        else -> Color(0xFFEF4444)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top bar: LG | TCL switcher + Settings button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF141417),
                border = BorderStroke(1.dp, Color(0xFF27272A)),
                modifier = Modifier.weight(1f)
            ) {
                Row(modifier = Modifier.padding(4.dp)) {
                    TvTogglePill(
                        label = "LG TV",
                        selected = target == TvTarget.LG,
                        onClick = { tap { onSelectTarget(TvTarget.LG) } },
                        modifier = Modifier.weight(1f)
                    )
                    TvTogglePill(
                        label = "TCL TV",
                        selected = target == TvTarget.TCL,
                        onClick = { tap { onSelectTarget(TvTarget.TCL) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF141417),
                border = BorderStroke(1.dp, Color(0xFF27272A))
            ) {
                IconButton(onClick = { tap(onOpenSettings) }) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = Color.White
                    )
                }
            }
        }

        // Connection status + quick Reconnect row
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFF121215),
            border = BorderStroke(1.dp, Color(0xFF232328)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(statusDotColor, CircleShape)
                )
                Text(
                    text = connectionStatus,
                    color = Color(0xFFE4E4E7),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { tap(onReconnect) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Reconnect",
                        tint = Color(0xFFA1A1AA),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // Power row: LG = Wake TV | Power Off; TCL = Wake | Restart | Power
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { tap(onWakeOnLan) },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF18261D),
                    contentColor = Color(0xFF86EFAC)
                )
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (target == TvTarget.LG) "Wake TV" else "Wake",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            if (target == TvTarget.TCL) {
                Button(
                    onClick = { tap(onRestartTcl) },
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF261F12),
                        contentColor = Color(0xFFFDE68A)
                    )
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Restart", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Button(
                onClick = { tap(onPower) },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF2D1417),
                    contentColor = Color(0xFFFCA5A5)
                )
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (target == TvTarget.LG) "Power Off" else "Power",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        // App Launcher (BBC iPlayer & Luna on LG; Apple TV + Getflix-guarded Peacock & JioHotstar on TCL)
        LauncherSection(
            target = target,
            shortcuts = shortcuts,
            gatewayStatus = gatewayStatus,
            requireConfirm = requireConfirmOnGetflix,
            tclNeedsRestart = tclNeedsRestart,
            onLaunch = { app -> tap { onLaunchApp(app) } },
            onRestartTcl = { tap(onRestartTcl) },
            onConfirmTclRestarted = onConfirmTclRestarted
        )

        // D-Pad + Subtitles + Back / Input / Home
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF101013),
            border = BorderStroke(1.dp, Color(0xFF222227)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp, horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DpadKey(Icons.Rounded.KeyboardArrowUp, "Up") { tap(onUp) }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DpadKey(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left") { tap(onLeft) }

                    Button(
                        onClick = { tap(onSelect) },
                        modifier = Modifier.size(82.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2A2A32),
                            contentColor = Color.White
                        )
                    ) {
                        Text("OK", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }

                    DpadKey(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right") { tap(onRight) }
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    DpadKey(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        description = "Down",
                        modifier = Modifier.align(Alignment.Center)
                    ) { tap(onDown) }

                    Button(
                        onClick = { tap(onCaptions) },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(width = 76.dp, height = 56.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1B1B20),
                            contentColor = Color.White
                        )
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Rounded.Subtitles,
                                contentDescription = "Subtitles",
                                modifier = Modifier.size(20.dp)
                            )
                            Text("Sub", fontSize = 11.sp, color = Color(0xFFA1A1AA))
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    NavActionButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        label = "Back",
                        onClick = { tap(onBack) },
                        modifier = Modifier.weight(1f)
                    )
                    NavActionButton(
                        icon = Icons.Rounded.SettingsInputHdmi,
                        label = "Input",
                        onClick = { tap(onInput) },
                        modifier = Modifier.weight(1f)
                    )
                    NavActionButton(
                        icon = Icons.Rounded.Home,
                        label = "Home",
                        onClick = { tap(onHome) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Volume row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RemoteIconTile(
                icon = Icons.AutoMirrored.Rounded.VolumeDown,
                label = "Vol -",
                onClick = { tap(onVolumeDown) },
                modifier = Modifier.weight(1f)
            )
            RemoteIconTile(
                icon = Icons.AutoMirrored.Rounded.VolumeOff,
                label = "Mute",
                onClick = { tap(onMute) },
                modifier = Modifier.weight(1f)
            )
            RemoteIconTile(
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                label = "Vol +",
                onClick = { tap(onVolumeUp) },
                modifier = Modifier.weight(1f)
            )
        }

        // Media playback row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RemoteIconTile(
                icon = Icons.Rounded.FastRewind,
                label = "Rew",
                onClick = { tap(onRewind) },
                modifier = Modifier.weight(1f)
            )
            RemoteIconTile(
                icon = Icons.Rounded.PlayArrow,
                label = "Play",
                onClick = { tap(onPlay) },
                modifier = Modifier.weight(1f)
            )
            RemoteIconTile(
                icon = Icons.Rounded.Pause,
                label = "Pause",
                onClick = { tap(onPause) },
                modifier = Modifier.weight(1f)
            )
            RemoteIconTile(
                icon = Icons.Rounded.FastForward,
                label = "Fwd",
                onClick = { tap(onFastForward) },
                modifier = Modifier.weight(1f)
            )
        }

        // Keyboard text sender
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = textInput,
                onValueChange = { textInput = it },
                placeholder = { Text("Type text to send to TV...", color = Color(0xFF71717A), fontSize = 14.sp) },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { textFieldFocused = it.isFocused },
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (textInput.isNotEmpty()) {
                            tap { onSendText(textInput) }
                            textInput = ""
                        }
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedContainerColor = Color(0xFF121215),
                    unfocusedContainerColor = Color(0xFF121215),
                    focusedBorderColor = Color(0xFF52525B),
                    unfocusedBorderColor = Color(0xFF27272A),
                    cursorColor = Color.White
                )
            )

            Button(
                onClick = {
                    if (textInput.isNotEmpty()) {
                        tap { onSendText(textInput) }
                        textInput = ""
                    }
                },
                modifier = Modifier.height(54.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF27272A),
                    contentColor = Color.White
                )
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
            }
        }

        Text(
            text = "Tip: your phone's side volume buttons also control the active TV.",
            color = Color(0xFF71717A),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
        )
    }

    if (showLgInputDialog) {
        AlertDialog(
            onDismissRequest = onDismissLgInputDialog,
            containerColor = Color(0xFF141418),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFE4E4E7),
            title = { Text("Select LG Input") },
            text = {
                when {
                    lgInputsLoading -> {
                        Text("Loading inputs from LG TV...", color = Color(0xFFA1A1AA), fontSize = 14.sp)
                    }
                    lgInputs.isEmpty() -> {
                        Text(
                            "No inputs returned yet. Make sure the LG TV is connected (and accept any permission popup on screen).",
                            color = Color(0xFFA1A1AA),
                            fontSize = 13.sp
                        )
                    }
                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            lgInputs.forEach { input ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            tap { onSelectLgInput(input) }
                                        }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = input.label,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (input.label != input.id) {
                                            Text(
                                                text = input.id,
                                                color = Color(0xFF71717A),
                                                fontSize = 11.sp
                                            )
                                        }
                                    }
                                    if (input.connected) {
                                        Box(
                                            modifier = Modifier
                                                .size(9.dp)
                                                .background(Color(0xFF22C55E), CircleShape)
                                        )
                                    }
                                }
                                HorizontalDivider(color = Color(0xFF24242A))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissLgInputDialog) {
                    Text("Close", color = Color(0xFFA1A1AA))
                }
            }
        )
    }
}

@Composable
private fun TvTogglePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) Color(0xFF2A2A32) else Color.Transparent,
            contentColor = if (selected) Color.White else Color(0xFF9CA3AF)
        )
    ) {
        Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun DpadKey(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.size(width = 92.dp, height = 72.dp),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF1B1B20),
            contentColor = Color.White
        )
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(46.dp))
    }
}

@Composable
private fun NavActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF1B1B20),
            contentColor = Color.White
        )
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun RemoteIconTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF16161A),
            contentColor = Color.White
        )
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
            Text(label, fontSize = 11.sp, color = Color(0xFFA1A1AA))
        }
    }
}
