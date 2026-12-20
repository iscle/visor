package com.macedonga.visor.util

import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build

/**
 * The glasses as Visor's companion device, as the Meta app holds them: Android lets a companion app open other apps
 * from the background, so directions and music open at once instead of waiting in a notification.
 */
fun companionAssociated(context: Context): Boolean = runCatching {
    val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) cdm.myAssociations.isNotEmpty() else cdm.associations.isNotEmpty()
}.getOrDefault(false)

/**
 * Asks Android to make the glasses at [address] Visor's companion device, or whichever device the person picks when the
 * address is not known. Android's own dialog comes through [ask].
 */
fun associateCompanion(
    context: Context,
    address: String?,
    ask: (IntentSender) -> Unit,
    failed: () -> Unit
) {
    val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return failed()
    val request = AssociationRequest.Builder()
        .apply {
            if (address != null) addDeviceFilter(
                BluetoothDeviceFilter.Builder().setAddress(address).build()
            )
        }
        .setSingleDevice(address != null)
        .build()
    val callback = object : CompanionDeviceManager.Callback() {
        // Before Android 13.
        @Deprecated("Deprecated in Java")
        override fun onDeviceFound(intentSender: IntentSender) = ask(intentSender)

        override fun onAssociationPending(intentSender: IntentSender) = ask(intentSender)

        override fun onFailure(error: CharSequence?) = failed()
    }
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) cdm.associate(
        request,
        context.mainExecutor,
        callback
    )
    else cdm.associate(request, callback, null)
}
