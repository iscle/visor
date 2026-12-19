package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.apps.AddResult
import com.macedonga.visor.domain.model.apps.WebApp
import kotlinx.coroutines.flow.StateFlow

/** The web apps on the glasses. */
interface WebAppRepository {
    val apps: StateFlow<List<WebApp>>

    /** Add a page, from the Display's CREATE or the Add sheet, with Meta's [manifest] (base64) for a catalogue app. */
    fun add(name: String, url: String, manifest: String? = null): AddResult
    fun remove(key: String): Boolean
}
