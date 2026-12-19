package com.macedonga.visor.domain.model.apps

/** A web app in Meta's catalogue for the glasses. */
data class CatalogueApp(
    val name: String,
    val url: String,
    /** Base64 of Meta's SignedWebAppManifest. Null when the entry has none. */
    val manifest: String?,
)
