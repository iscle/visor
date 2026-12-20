package com.macedonga.visor.util

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Several flows as a screen's state, as the architecture guide has it: worked out once for every collector, kept up
 * while the screen watches and for [STOP_TIMEOUT_MS] after (a rotation does not start it over). Its first value is
 * theirs now, so the screen's first frame has it.
 */
fun <T> ViewModel.uiState(vararg sources: StateFlow<*>, read: () -> T): StateFlow<T> =
    combine(sources.toList()) { read() }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        read()
    )

const val STOP_TIMEOUT_MS = 5_000L
