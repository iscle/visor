package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.PhoneItem
import kotlinx.coroutines.flow.StateFlow

/** Visor's photos and videos on the phone. */
interface PhoneLibraryRepository {
    val listed: StateFlow<List<PhoneItem>?>
    val leaving: StateFlow<Set<String>>
    val undoable: StateFlow<Int>
    fun reload()

    /** The person said later when asked to let Visor read where photos were taken. */
    val placesPutOff: StateFlow<Boolean>
    fun putPlacesOff()

    /** Takes [uris] out of sight at once; they go to the trash once [UNDO_MS] passes without [undo]. */
    fun delete(uris: Collection<String>, then: (String) -> Unit = {})
    fun undo()

    /** Sends copies something else replaced to the trash. */
    fun remove(uris: Collection<String>)
    fun setFavorite(uris: Collection<String>, favorite: Boolean)
}
