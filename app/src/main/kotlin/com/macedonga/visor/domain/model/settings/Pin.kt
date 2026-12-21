package com.macedonga.visor.domain.model.settings

import kotlinx.coroutines.flow.StateFlow

/** A pin id taken apart. */
sealed interface Pin

data class GlassesPin(val key: String) : Pin

data class TogglePin(val id: String) : Pin

data class FeaturePin(val id: String) : Pin

object PinId {
    fun glasses(key: String) = "g:$key"
    fun visor(id: String) = "v:$id"
    fun feature(id: String) = "f:$id"
}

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
