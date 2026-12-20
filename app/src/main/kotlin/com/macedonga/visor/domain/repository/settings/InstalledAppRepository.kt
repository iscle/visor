package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.settings.PhoneApp

/** The phone's apps, with icons of type [I]. */
interface InstalledAppRepository<I> {
    /** Every app with a launcher entry and every other app that has [sent] something, by name, but Visor itself. */
    suspend fun launchable(sent: Set<String>): List<PhoneApp<I>>
}
