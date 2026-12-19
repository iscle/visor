package com.macedonga.visor.domain.repository.apps

import kotlinx.coroutines.flow.StateFlow

/** Whether other apps may drive the glasses through Visor. */
interface DeveloperRepository {
    val on: StateFlow<Boolean>
    val token: StateFlow<String>
    val tokenRequired: StateFlow<Boolean>
    fun set(on: Boolean)
    fun requireToken(required: Boolean)

    /** A new token: apps holding the old one lose their frames and, while it is required, their actions. */
    fun renewToken()
}
