package com.macedonga.visor.data.link

import com.macedonga.visor.domain.repository.glasses.LinkKindRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which Bluetooth link the session rides on: RFCOMM, or the LE channel the glasses keep while asleep. */
@Singleton
class DefaultLinkKindRepository @Inject constructor() : LinkKindRepository {
    private val _overLe = MutableStateFlow(false)
    override val overLe: StateFlow<Boolean> = _overLe.asStateFlow()

    override fun set(le: Boolean) {
        _overLe.value = le
    }
}
