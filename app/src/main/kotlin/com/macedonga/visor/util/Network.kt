package com.macedonga.visor.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build

/**
 * What Wi-Fi Direct needs at runtime: location before Android 13, Nearby devices from 13, and from
 * 17 local network access too, without which the glasses' socket silently never answers.
 */
val wifiDirectPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 37 -> arrayOf(
        Manifest.permission.NEARBY_WIFI_DEVICES,
        Manifest.permission.ACCESS_LOCAL_NETWORK
    )

    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

fun wifiDirectAllowed(context: Context): Boolean =
    wifiDirectPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** What reaching the glasses over a local network or SoftAP needs at runtime: local network access from Android 17. */
val localNetworkPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 37 -> arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK)
    else -> emptyArray()
}

fun localNetworkAllowed(context: Context): Boolean =
    localNetworkPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

fun wifiIsOn(context: Context): Boolean =
    context.getSystemService(WifiManager::class.java)?.isWifiEnabled == true

/** The SSID of the Wi-Fi network the phone is on, when Android gives it. */
@Suppress("DEPRECATION")
fun phoneWifiSsid(context: Context): String? =
    context.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
        ?.removeSurrounding("\"")
        ?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

/** True when the phone has a path to a LAN or routed network: Wi-Fi on, Ethernet, or a VPN. */
fun lanReachable(context: Context): Boolean {
    if (wifiIsOn(context)) return true
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || caps.hasTransport(
        NetworkCapabilities.TRANSPORT_VPN
    )
}
