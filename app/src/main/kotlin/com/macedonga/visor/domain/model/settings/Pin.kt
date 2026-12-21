package com.macedonga.visor.domain.model.settings

import kotlinx.coroutines.flow.StateFlow

/** A pin id taken apart. */
sealed interface Pin {
    companion object {
        fun glassesId(key: String) = "g:$key"
        fun visorId(id: String) = "v:$id"
        fun featureId(id: String) = "f:$id"
    }
}

data class GlassesPin(val key: String) : Pin

data class TogglePin(val id: String) : Pin

data class FeaturePin(val id: String) : Pin

fun String.toPin(): Pin? = when {
    this.startsWith("g:") -> GlassesPin(this.drop(2))
    this.startsWith("v:") -> TogglePin(this.drop(2))
    this.startsWith("f:") -> FeaturePin(this.drop(2))
    else -> null
}

/** One of Visor's own switches, as a tile or a search result can show it. */
class VisorToggle(
    val id: String,
    val label: Int,
    val note: Int?,
    val topic: Topic,
    val on: StateFlow<Boolean>,
    val set: (Boolean) -> Unit,
)
