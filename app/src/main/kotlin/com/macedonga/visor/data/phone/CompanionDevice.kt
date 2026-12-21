package com.macedonga.visor.data.phone

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.macedonga.visor.util.companionAssociated
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Android's companion device manager, as far as data needs it: opening apps, and the associations' bonds. */
class CompanionDevice @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager get() = context.getSystemService(CompanionDeviceManager::class.java)

    /** Android lets Visor open another app while one of its activities is in front, or as the glasses' companion. */
    fun mayOpenApps(): Boolean = ActivityManager.RunningAppProcessInfo()
        .also(ActivityManager::getMyMemoryState).importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
        context.companionAssociated()

    /** Visor's association with the device at [address], by its id, or null. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun id(address: String): Int? = runCatching {
        manager?.myAssociations?.firstOrNull { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }?.id
    }.getOrNull()

    /** Has Android remove the phone's bond with the device of association [id]; the device's own removeBond is a system API. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    @SuppressLint("MissingPermission")
    fun removeBond(id: Int, failed: (Throwable) -> Unit = {}): Boolean =
        runCatching { manager?.removeBond(id) == true }.onFailure(failed).getOrDefault(false)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun disassociate(id: Int): Boolean = runCatching {
        val cdm = manager ?: return false
        cdm.disassociate(id)
        true
    }.getOrDefault(false)
}
