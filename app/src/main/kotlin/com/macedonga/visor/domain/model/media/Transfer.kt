package com.macedonga.visor.domain.model.media

/** A file in flight. */
data class Transfer(val uuid: String, val received: Long, val size: Long, val bytesPerSecond: Long)
