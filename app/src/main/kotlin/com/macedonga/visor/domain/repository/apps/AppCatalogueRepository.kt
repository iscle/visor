package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.apps.CatalogueApp

/** Meta's list of web apps. */
interface AppCatalogueRepository {
    /** Meta's list for the glasses with [serial] running [release], asked for with the user's Meta login. */
    suspend fun fetch(serial: String, release: String): List<CatalogueApp>
}
