package com.local.tvremote.model

enum class TvTarget { LG, TCL }

data class AppShortcut(
    val id: String,
    val label: String,
    val lgAppId: String = "",
    val tclLaunchUri: String = "",
    val showOnLg: Boolean = false,
    val showOnTcl: Boolean = true,
    val requiresGetflix: Boolean = false
)

data class TvSettings(
    val lgIp: String = "",
    val lgMac: String = "",
    val lgClientKey: String = "",
    val lgUseSecureSocket: Boolean = true,
    val tclIp: String = "",
    val tclGetflixIp: String = "",
    val tclMac: String = "",
    val getflixGatewayIp: String = "",
    val requireConfirmOnGetflixApps: Boolean = true,
    val shortcuts: List<AppShortcut> = defaultShortcuts()
)

fun defaultShortcuts(): List<AppShortcut> = listOf(
    AppShortcut(
        id = "iplayer",
        label = "BBC iPlayer",
        lgAppId = "bbc.iplayer.3.0",
        tclLaunchUri = "",
        showOnLg = true,
        showOnTcl = false,
        requiresGetflix = false
    ),
    AppShortcut(
        id = "luna",
        label = "Luna",
        lgAppId = "com.amazon.luna",
        tclLaunchUri = "",
        showOnLg = true,
        showOnTcl = false,
        requiresGetflix = false
    ),
    AppShortcut(
        id = "appletv",
        label = "Apple TV",
        tclLaunchUri = "https://tv.apple.com",
        showOnLg = false,
        showOnTcl = true,
        requiresGetflix = false
    ),
    AppShortcut(
        id = "peacock",
        label = "Peacock",
        tclLaunchUri = "https://www.peacocktv.com/deeplink",
        showOnLg = false,
        showOnTcl = true,
        requiresGetflix = true
    ),
    AppShortcut(
        id = "jiohotstar",
        label = "JioHotstar",
        tclLaunchUri = "hotstar://in/home",
        showOnLg = false,
        showOnTcl = true,
        requiresGetflix = true
    )
)

data class InstalledTvApp(
    val title: String,
    val id: String
)

data class LgInput(
    val id: String,
    val label: String,
    val connected: Boolean = false
)

sealed class GatewayStatus {
    data object Unconfigured : GatewayStatus()
    data class Matched(val gatewayIp: String) : GatewayStatus()
    data class Mismatch(val currentGateway: String?, val expectedGateway: String) : GatewayStatus()
}
