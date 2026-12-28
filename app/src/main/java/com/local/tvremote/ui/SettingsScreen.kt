package com.local.tvremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.tvremote.model.InstalledTvApp
import com.local.tvremote.model.TvSettings
import com.local.tvremote.model.defaultShortcuts

@Composable
fun SettingsScreen(
    settings: TvSettings,
    lgStatus: String,
    tclStatus: String,
    tclAwaitingPin: Boolean,
    lgInstalledApps: List<InstalledTvApp>,
    onSave: (TvSettings) -> Unit,
    onBack: () -> Unit,
    onScanLgApps: () -> Unit,
    onStartTclPairing: (String) -> Unit,
    onSubmitTclPin: (String) -> Unit,
    onCancelTclPairing: () -> Unit,
    onExportSettings: (TvSettings) -> Unit,
    onImportSettings: () -> Unit
) {
    val context = LocalContext.current

    var lgIp by remember(settings) { mutableStateOf(settings.lgIp) }
    var lgMac by remember(settings) { mutableStateOf(settings.lgMac) }
    var lgClientKey by remember(settings) { mutableStateOf(settings.lgClientKey) }
    var lgUseSecure by remember(settings) { mutableStateOf(settings.lgUseSecureSocket) }

    var tclIp by remember(settings) { mutableStateOf(settings.tclIp) }
    var tclGetflixIp by remember(settings) { mutableStateOf(settings.tclGetflixIp) }
    var tclMac by remember(settings) { mutableStateOf(settings.tclMac) }
    var pinCode by remember { mutableStateOf("") }

    var getflixGateway by remember(settings) { mutableStateOf(settings.getflixGatewayIp) }
    var requireConfirm by remember(settings) { mutableStateOf(settings.requireConfirmOnGetflixApps) }
    var currentGatewayNote by remember {
        mutableStateOf(detectCurrentWifiGateway(context) ?: "not detected")
    }

    var shortcuts by remember(settings) { mutableStateOf(settings.shortcuts) }

    fun buildUpdatedSettings(): TvSettings = TvSettings(
        lgIp = lgIp.trim(),
        lgMac = lgMac.trim(),
        lgClientKey = lgClientKey.trim(),
        lgUseSecureSocket = lgUseSecure,
        tclIp = tclIp.trim(),
        tclGetflixIp = tclGetflixIp.trim(),
        tclMac = tclMac.trim(),
        getflixGatewayIp = getflixGateway.trim(),
        requireConfirmOnGetflixApps = requireConfirm,
        shortcuts = shortcuts
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
                Text(
                    text = "Settings",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Button(
                onClick = { onSave(buildUpdatedSettings()) },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF22C55E),
                    contentColor = Color.Black
                )
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        }

        // --- LG TV SECTION ---
        SettingsCard(title = "LG TV (webOS)") {
            Text(text = "Status: $lgStatus", color = Color(0xFFA1A1AA), fontSize = 12.sp)

            DarkTextField(
                value = lgIp,
                onValueChange = { lgIp = it },
                label = "LG TV IP Address",
                placeholder = "e.g. 192.168.0.50"
            )

            DarkTextField(
                value = lgMac,
                onValueChange = { lgMac = it },
                label = "LG MAC Address (optional, for Wake TV)",
                placeholder = "e.g. AA:BB:CC:DD:EE:FF"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Secure connection (port 3001)", color = Color.White, fontSize = 14.sp)
                    Text(
                        "Leave on for newer LG TVs; turn off for older port 3000 models",
                        color = Color(0xFF71717A),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = lgUseSecure,
                    onCheckedChange = { lgUseSecure = it },
                    colors = switchColors()
                )
            }

            if (lgClientKey.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("LG pairing key saved", color = Color(0xFF86EFAC), fontSize = 12.sp)
                    TextButton(onClick = { lgClientKey = "" }) {
                        Text("Clear key", color = Color(0xFFFCA5A5), fontSize = 12.sp)
                    }
                }
            }

            OutlinedButton(
                onClick = onScanLgApps,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF3F3F46)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Text("Scan installed LG apps (finds BBC iPlayer ID)")
            }

            if (lgInstalledApps.isNotEmpty()) {
                Text(
                    text = "Tap an app below to copy its ID into BBC iPlayer:",
                    color = Color(0xFF93C5FD),
                    fontSize = 12.sp
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A0A0C), RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    lgInstalledApps.forEach { app ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    shortcuts = shortcuts.map {
                                        if (it.id == "iplayer") it.copy(lgAppId = app.id) else it
                                    }
                                }
                                .padding(vertical = 4.dp)
                        ) {
                            Text(app.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(app.id, color = Color(0xFF71717A), fontSize = 11.sp)
                        }
                        HorizontalDivider(color = Color(0xFF1F1F23))
                    }
                }
            }
        }

        // --- TCL GOOGLE TV SECTION ---
        SettingsCard(title = "TCL TV (Google TV / Android TV)") {
            Text(text = "Status: $tclStatus", color = Color(0xFFA1A1AA), fontSize = 12.sp)

            DarkTextField(
                value = tclIp,
                onValueChange = { tclIp = it },
                label = "TCL IP — Standard Router",
                placeholder = "e.g. 192.168.0.51"
            )

            DarkTextField(
                value = tclGetflixIp,
                onValueChange = { tclGetflixIp = it },
                label = "TCL IP — Getflix Router (auto-switches)",
                placeholder = "e.g. 192.168.1.50"
            )

            DarkTextField(
                value = tclMac,
                onValueChange = { tclMac = it },
                label = "TCL MAC Address (optional, for Wake TV)",
                placeholder = "e.g. AA:BB:CC:DD:EE:FF"
            )

            Button(
                onClick = {
                    val gw = detectCurrentWifiGateway(context)
                    val targetIp = if (
                        tclGetflixIp.isNotBlank() &&
                        getflixGateway.isNotBlank() &&
                        gw == getflixGateway.trim()
                    ) {
                        tclGetflixIp
                    } else {
                        tclIp
                    }
                    onStartTclPairing(targetIp.trim())
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF27272A),
                    contentColor = Color.White
                )
            ) {
                Text("Pair TCL TV (shows 6-character code on TV)")
            }

            if (tclAwaitingPin) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1C1917),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Type the 6-character code shown on your TCL screen:",
                            color = Color(0xFFFDE68A),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        DarkTextField(
                            value = pinCode,
                            onValueChange = { pinCode = it.uppercase().take(6) },
                            label = "6-character pairing code",
                            placeholder = "e.g. 4A9F1C"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    pinCode = ""
                                    onCancelTclPairing()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, Color(0xFF52525B)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFD4D4D8))
                            ) {
                                Text("Cancel")
                            }
                            Button(
                                onClick = {
                                    onSubmitTclPin(pinCode)
                                    pinCode = ""
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFF59E0B),
                                    contentColor = Color.Black
                                )
                            ) {
                                Text("Submit Code", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // --- GETFLIX ROUTER GUARD SECTION ---
        SettingsCard(title = "Getflix Router Safety Guard (TCL)") {
            Text(
                text = "Current phone Wi-Fi gateway: $currentGatewayNote",
                color = Color(0xFFA1A1AA),
                fontSize = 12.sp
            )

            DarkTextField(
                value = getflixGateway,
                onValueChange = { getflixGateway = it },
                label = "Getflix Router Gateway IP",
                placeholder = "e.g. 192.168.1.1"
            )

            OutlinedButton(
                onClick = {
                    val gw = detectCurrentWifiGateway(context)
                    currentGatewayNote = gw ?: "not detected"
                    if (gw != null) getflixGateway = gw
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF3F3F46)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Text("Use current Wi-Fi gateway (tap while on Getflix)")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Confirm before Peacock / JioHotstar", color = Color.White, fontSize = 14.sp)
                    Text(
                        "Always pop up a safety check before launching either app",
                        color = Color(0xFF71717A),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = requireConfirm,
                    onCheckedChange = { requireConfirm = it },
                    colors = switchColors()
                )
            }
        }

        // --- APP LAUNCHER LINKS SECTION ---
        SettingsCard(title = "App Launcher IDs & Links") {
            shortcuts.forEach { shortcut ->
                Text(
                    text = shortcut.label + if (shortcut.requiresGetflix) " (TCL + Getflix)" else " (LG & TCL)",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (shortcut.showOnLg) {
                    DarkTextField(
                        value = shortcut.lgAppId,
                        onValueChange = { newId ->
                            shortcuts = shortcuts.map {
                                if (it.id == shortcut.id) it.copy(lgAppId = newId) else it
                            }
                        },
                        label = "${shortcut.label} — LG App ID",
                        placeholder = "e.g. bbc.iplayer.3.0"
                    )
                }
                if (shortcut.showOnTcl) {
                    DarkTextField(
                        value = shortcut.tclLaunchUri,
                        onValueChange = { newUri ->
                            shortcuts = shortcuts.map {
                                if (it.id == shortcut.id) it.copy(tclLaunchUri = newUri) else it
                            }
                        },
                        label = "${shortcut.label} — TCL Launch Link",
                        placeholder = "e.g. market://launch?id=..."
                    )
                }
                HorizontalDivider(color = Color(0xFF232328))
            }

            TextButton(onClick = { shortcuts = defaultShortcuts() }) {
                Text("Reset app links to defaults", color = Color(0xFFA1A1AA), fontSize = 12.sp)
            }
        }

        // --- BACKUP & TRANSFER SECTION ---
        SettingsCard(title = "Backup & Transfer (Export / Import)") {
            Text(
                text = "Exports all TV IPs, MACs, LG pairing key, Getflix rules, and app links to a JSON file. On a second phone, import the file and do the 6-character TCL code once.",
                color = Color(0xFFA1A1AA),
                fontSize = 12.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onExportSettings(buildUpdatedSettings()) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF3F3F46)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Text("Export JSON")
                }
                OutlinedButton(
                    onClick = onImportSettings,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF3F3F46)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Text("Import JSON")
                }
            }
        }

        Button(
            onClick = { onSave(buildUpdatedSettings()) },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF22C55E),
                contentColor = Color.Black
            )
        ) {
            Text("Save & Connect", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF121215),
        border = BorderStroke(1.dp, Color(0xFF242429)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun DarkTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.sp) },
        placeholder = { Text(placeholder, color = Color(0xFF52525B), fontSize = 13.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedContainerColor = Color(0xFF0A0A0C),
            unfocusedContainerColor = Color(0xFF0A0A0C),
            focusedBorderColor = Color(0xFF71717A),
            unfocusedBorderColor = Color(0xFF27272A),
            focusedLabelColor = Color(0xFFD4D4D8),
            unfocusedLabelColor = Color(0xFFA1A1AA),
            cursorColor = Color.White
        )
    )
}

@Composable
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.Black,
    checkedTrackColor = Color(0xFF22C55E),
    uncheckedThumbColor = Color(0xFFA1A1AA),
    uncheckedTrackColor = Color(0xFF27272A)
)
