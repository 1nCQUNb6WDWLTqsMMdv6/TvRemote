package com.local.tvremote.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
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
    val wifiNetwork = cm.allNetworks.firstOrNull { net ->
        val caps = cm.getNetworkCapabilities(net)
        caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } ?: cm.activeNetwork ?: return null

    val linkProps = cm.getLinkProperties(wifiNetwork)
    return linkProps?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
        ?.gateway?.hostAddress
}

fun checkWifiGateway(context: Context, expectedGateway: String): GatewayStatus {
    val cleanExpected = expectedGateway.trim()
    if (cleanExpected.isEmpty()) return GatewayStatus.Unconfigured

    val gateway = detectCurrentWifiGateway(context)
    return if (gateway == cleanExpected) {
        GatewayStatus.Matched(gateway)
    } else {
        GatewayStatus.Mismatch(gateway, cleanExpected)
    }
}

@Composable
fun LauncherSection(
    target: TvTarget,
    shortcuts: List<AppShortcut>,
    gatewayStatus: GatewayStatus,
    requireConfirm: Boolean,
    onLaunch: (AppShortcut) -> Unit,
    modifier: Modifier = Modifier
) {
    val visibleApps = shortcuts.filter { shortcut ->
        when (target) {
            TvTarget.LG -> shortcut.showOnLg
            TvTarget.TCL -> shortcut.showOnTcl
        }
    }
    val standardApps = visibleApps.filter { !it.requiresGetflix }
    val getflixApps = visibleApps.filter { it.requiresGetflix }
    val activeTvLabel = if (target == TvTarget.LG) "LG TV" else "TCL TV"

    var pendingApp by remember { mutableStateOf<AppShortcut?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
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
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1F1F23),
                            contentColor = Color.White
                        )
                    ) {
                        Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (getflixApps.isNotEmpty()) {
            val style = when (gatewayStatus) {
                is GatewayStatus.Matched -> BannerStyle(
                    bg = Color(0xFF102A1C),
                    border = Color(0xFF2E7D52),
                    text = "Getflix gateway ${gatewayStatus.gatewayIp} detected — check TCL TV is also on it",
                    icon = Icons.Rounded.CheckCircle
                )
                is GatewayStatus.Mismatch -> {
                    val found = gatewayStatus.currentGateway ?: "unknown"
                    BannerStyle(
                        bg = Color(0xFF331414),
                        border = Color(0xFFD34747),
                        text = "STOP — Phone gateway is $found (expected ${gatewayStatus.expectedGateway}). Plug in Getflix router!",
                        icon = Icons.Rounded.Warning
                    )
                }
                GatewayStatus.Unconfigured -> BannerStyle(
                    bg = Color(0xFF2E2208),
                    border = Color(0xFFD69A1F),
                    text = "GETFLIX ROUTER ONLY — Plug it in before opening Peacock or JioHotstar",
                    icon = Icons.Rounded.Warning
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = style.bg,
                border = BorderStroke(1.dp, style.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = style.icon,
                            contentDescription = null,
                            tint = style.border,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = style.text,
                            color = Color(0xFFF5F5F5),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 16.sp
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        getflixApps.forEach { app ->
                            OutlinedButton(
                                onClick = {
                                    if (requireConfirm || gatewayStatus is GatewayStatus.Mismatch) {
                                        pendingApp = app
                                    } else {
                                        onLaunch(app)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, style.border.copy(alpha = 0.8f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = Color(0xFF141416),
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

    pendingApp?.let { app ->
        AlertDialog(
            onDismissRequest = { pendingApp = null },
            containerColor = Color(0xFF18181B),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFD4D4D8),
            icon = {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color(0xFFF59E0B))
            },
            title = { Text("Is the Getflix router plugged in?") },
            text = {
                val mismatchNote = if (gatewayStatus is GatewayStatus.Mismatch) {
                    "\n\nHeads up: this phone's Wi-Fi gateway (${gatewayStatus.currentGateway ?: "unknown"}) does not match your saved Getflix gateway (${gatewayStatus.expectedGateway})."
                } else ""
                Text(
                    "Launching ${app.label} on $activeTvLabel over your standard router can break your login/session.$mismatchNote"
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingApp = null }) {
                    Text("Cancel", color = Color(0xFFA1A1AA))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingApp = null
                        onLaunch(app)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD69A1F))
                ) {
                    Text("Yes, launch ${app.label}", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

private data class BannerStyle(
    val bg: Color,
    val border: Color,
    val text: String,
    val icon: ImageVector
)
