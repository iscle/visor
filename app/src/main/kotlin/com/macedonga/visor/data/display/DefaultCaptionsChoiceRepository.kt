package com.macedonga.visor.data.display

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.repository.display.CaptionsChoiceRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

@Singleton
class DefaultCaptionsChoiceRepository @Inject constructor(stores: Stores) : CaptionsChoiceRepository {
    private val saved = stores.part(Shelf.SETTINGS, "captions", CaptionsChoice())
    override val choice: StateFlow<CaptionsChoice> get() = saved.state

    override fun choose(choice: CaptionsChoice) = saved.update { choice }
}
