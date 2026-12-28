package com.local.tvremote.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.tvremote.model.AppShortcut
import com.local.tvremote.model.GatewayStatus
import com.local.tvremote.model.TvTarget
import java.net.Inet4Address

@Suppress("DEPRECATION")
fun detectCurrentWifiGateway(context: Context): String? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val wifiNet = cm.allNetworks.firstOrNull { net ->
        val caps = cm.getNetworkCapabilities(net)
        caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } ?: cm.activeNetwork

    val linkProps = wifiNet?.let { cm.getLinkProperties(it) }
    val routeGateway = linkProps?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
        ?.gateway
        ?.hostAddress
    if (!routeGateway.isNullOrBlank() && routeGateway != "0.0.0.0") {
        return routeGateway
    }

    val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    val gwInt = wifiMgr?.dhcpInfo?.gateway ?: 0
    if (gwInt != 0) {
        return "${gwInt and 0xFF}.${(gwInt shr 8) and 0xFF}.${(gwInt shr 16) and 0xFF}.${(gwInt shr 24) and 0xFF}"
    }
    return null
}

fun checkWifiGateway(context: Context, expectedGateway: String): GatewayStatus {
    val expected = expectedGateway.trim()
    if (expected.isEmpty()) return GatewayStatus.Unconfigured
    val current = detectCurrentWifiGateway(context)
    return if (current == expected) {
        GatewayStatus.Matched(current)
    } else {
        GatewayStatus.Mismatch(current, expected)
    }
}

@Composable
fun LauncherSection(
    target: TvTarget,
    shortcuts: List<AppShortcut>,
    gatewayStatus: GatewayStatus,
    requireConfirm: Boolean,
    tclNeedsRestart: Boolean,
    onLaunch: (AppShortcut) -> Unit,
    onRestartTcl: () -> Unit,
    onConfirmTclRestarted: () -> Unit
) {
    var pendingApp by remember { mutableStateOf<AppShortcut?>(null) }

    val standardApps = shortcuts.filter {
        !it.requiresGetflix && ((target == TvTarget.LG && it.showOnLg) || (target == TvTarget.TCL && it.showOnTcl))
    }
    val getflixApps = shortcuts.filter {
        it.requiresGetflix && target == TvTarget.TCL && it.showOnTcl
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (standardApps.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                standardApps.forEach { app ->
                    Button(
                        onClick = { onLaunch(app) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1C1C22),
                            contentColor = Color.White
                        )
                    ) {
                        Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (getflixApps.isNotEmpty()) {
            val (borderColor, bgColor, textColor, bannerText) = when (gatewayStatus) {
                is GatewayStatus.Matched -> {
                    if (tclNeedsRestart) {
                        Quad(
                            Color(0xFFF59E0B),
                            Color(0xFF1F190F),
                            Color(0xFFFDE68A),
                            "Getflix (${gatewayStatus.gatewayIp}) — Restart TCL TV to clear UK DNS first"
                        )
                    } else {
                        Quad(
                            Color(0xFF22C55E),
                            Color(0xFF0E1F14),
                            Color(0xFF86EFAC),
                            "Getflix router active (${gatewayStatus.gatewayIp}) — ready"
                        )
                    }
                }
                is GatewayStatus.Mismatch -> Quad(
                    Color(0xFFEF4444),
                    Color(0xFF241012),
                    Color(0xFFFCA5A5),
                    "STOP — Standard router (${gatewayStatus.currentGateway ?: "unknown"}), NOT Getflix (${gatewayStatus.expectedGateway})"
                )
                is GatewayStatus.Unconfigured -> Quad(
                    Color(0xFFF59E0B),
                    Color(0xFF1F190F),
                    Color(0xFFFDE68A),
                    "Set Getflix gateway IP in Settings to guard these apps"
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = bgColor,
                border = BorderStroke(1.dp, borderColor),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = bannerText,
                        color = textColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        getflixApps.forEach { app ->
                            Button(
                                onClick = {
                                    val mustPrompt = requireConfirm ||
                                        gatewayStatus !is GatewayStatus.Matched ||
                                        tclNeedsRestart
                                    if (mustPrompt) {
                                        pendingApp = app
                                    } else {
                                        onLaunch(app)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF27272F),
                                    contentColor = Color.White
                                )
                            ) {
                                Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    val appToConfirm = pendingApp
    if (appToConfirm != null) {
        val isOnGetflix = gatewayStatus is GatewayStatus.Matched
        if (isOnGetflix && tclNeedsRestart) {
            AlertDialog(
                onDismissRequest = { pendingApp = null },
                containerColor = Color(0xFF141418),
                titleContentColor = Color(0xFFFDE68A),
                textContentColor = Color(0xFFE4E4E7),
                title = { Text("Restart TCL before ${appToConfirm.label}?") },
                text = {
                    Text(
                        "You recently switched onto the Getflix router. Swapping cables without restarting the TCL TV can leave UK DNS cached, causing region errors or logging out JioHotstar."
                    )
                },
                confirmButton = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                pendingApp = null
                                onRestartTcl()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFF59E0B),
                                contentColor = Color.Black
                            )
                        ) {
                            Text("Open TCL Restart Menu", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                pendingApp = null
                                onConfirmTclRestarted()
                                onLaunch(appToConfirm)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, Color(0xFF22C55E)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF86EFAC))
                        ) {
                            Text("I've Already Restarted — Launch")
                        }
                        TextButton(
                            onClick = { pendingApp = null },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel", color = Color(0xFFA1A1AA))
                        }
                    }
                }
            )
        } else {
            val isMismatch = gatewayStatus is GatewayStatus.Mismatch
            AlertDialog(
                onDismissRequest = { pendingApp = null },
                containerColor = Color(0xFF141418),
                titleContentColor = if (isMismatch) Color(0xFFFCA5A5) else Color.White,
                textContentColor = Color(0xFFE4E4E7),
                title = {
                    Text(
                        if (isMismatch) "Warning: Wrong Router Detected!"
                        else "Launch ${appToConfirm.label}?"
                    )
                },
                text = {
                    Text(
                        when (gatewayStatus) {
                            is GatewayStatus.Mismatch ->
                                "Your phone is on ${gatewayStatus.currentGateway ?: "standard Wi-Fi"}, NOT your Getflix router (${gatewayStatus.expectedGateway}). Opening ${appToConfirm.label} now could invalidate your login."
                            is GatewayStatus.Matched ->
                                "Getflix router (${gatewayStatus.gatewayIp}) is active. Confirm your TCL TV is also plugged into the Getflix router before opening ${appToConfirm.label}."
                            is GatewayStatus.Unconfigured ->
                                "Getflix gateway guard is not set up yet. Confirm the TCL TV is on the Getflix router before opening ${appToConfirm.label}."
                        }
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingApp = null
                            onLaunch(appToConfirm)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isMismatch) Color(0xFFDC2626) else Color(0xFF22C55E),
                            contentColor = if (isMismatch) Color.White else Color.Black
                        )
                    ) {
                        Text(
                            if (isMismatch) "Launch Anyway" else "Yes, Launch",
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingApp = null }) {
                        Text("Cancel", color = Color(0xFFA1A1AA))
                    }
                }
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
