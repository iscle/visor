package com.macedonga.visor.data.display

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.repository.display.PrompterScriptRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** The one script and how it shows, kept on the phone. */
@Singleton
class DefaultPrompterScriptRepository @Inject constructor(stores: Stores) : PrompterScriptRepository {
    private val saved = stores.part(Shelf.SETTINGS, "teleprompter", Script())
    override val text: StateFlow<String> = saved.field { it.text }
    override val look: StateFlow<PrompterLook> = saved.field { it.look }

    override fun setText(text: String) = saved.update { it.copy(text = text) }

    override fun setLook(look: PrompterLook) = saved.update { it.copy(look = look) }

    @Serializable
    private data class Script(val text: String = "", val look: PrompterLook = PrompterLook())
}
