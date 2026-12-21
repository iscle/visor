package com.macedonga.visor.presentation.common

import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build

/**
 * Asks Android to make the glasses at [address] Visor's companion device, or whichever device the person picks when the
 * address is not known. Android's own dialog comes through [ask].
 */
fun Context.associateCompanion(
    address: String?,
    ask: (IntentSender) -> Unit,
    failed: () -> Unit
) {
    val cdm = getSystemService(CompanionDeviceManager::class.java) ?: return failed()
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
        mainExecutor,
        callback
    )
    else cdm.associate(request, callback, null)
}
