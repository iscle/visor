package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.Kept

/** Makes a photo again from what it was taken as. [Image] is the platform's bitmap. */
interface PhotoEditRepository<Image> {
    /** The picture an edit starts from, full size: the picked frame of the clip, or the still. */
    suspend fun source(kept: Kept, frameUs: Long?): Image?

    /** Every frame's time in the clip, for the editor's strip. */
    suspend fun frameTimes(kept: Kept): List<Long>

    /** The clip's frames, small, for the editor's strip: decoded a few at a time from the start, in one pass. */
    suspend fun strip(kept: Kept): List<Image>

    /** Writes [kept] again with [edit], in place. The photo keeps its name, its time and its clip. */
    suspend fun apply(kept: Kept, edit: Edit): Kept
}
