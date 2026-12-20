package com.macedonga.visor.data.phone

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.macedonga.visor.util.companionAssociated

/** Android lets Visor open another app while one of its activities is in front, or as the glasses' companion. */
fun mayOpenApps(context: Context): Boolean = ActivityManager.RunningAppProcessInfo()
    .also(ActivityManager::getMyMemoryState).importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
        companionAssociated(context)

/** Visor's association with the device at [address], by its id, or null. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
fun companionId(context: Context, address: String): Int? = runCatching {
    context.getSystemService(CompanionDeviceManager::class.java)?.myAssociations
        ?.firstOrNull { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }?.id
}.getOrNull()

/** Has Android remove the phone's bond with the device of association [id]; the device's own removeBond is a system API. */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@SuppressLint("MissingPermission")
fun removeCompanionBond(context: Context, id: Int, failed: (Throwable) -> Unit = {}): Boolean =
    runCatching {
        context.getSystemService(CompanionDeviceManager::class.java)?.removeBond(id) == true
    }.onFailure(failed).getOrDefault(false)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
fun disassociateCompanion(context: Context, id: Int): Boolean = runCatching {
    val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
    cdm.disassociate(id)
    true
}.getOrDefault(false)
