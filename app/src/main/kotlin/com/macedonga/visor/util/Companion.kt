package com.macedonga.visor.util

import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.Build

/**
 * The glasses as Visor's companion device, as the Meta app holds them: Android lets a companion app open other apps
 * from the background, so directions and music open at once instead of waiting in a notification.
 */
fun Context.companionAssociated(): Boolean = runCatching {
    val cdm = getSystemService(CompanionDeviceManager::class.java) ?: return false
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) cdm.myAssociations.isNotEmpty() else cdm.associations.isNotEmpty()
}.getOrDefault(false)
