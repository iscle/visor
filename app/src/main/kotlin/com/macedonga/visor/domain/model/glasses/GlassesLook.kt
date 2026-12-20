package com.macedonga.visor.domain.model.glasses

import com.macedonga.visor.R
import kotlinx.serialization.Serializable

/**
 * How a pair looks, as Meta's records have it: the frame's style and colour and the lenses, each a code
 * (`WAYFARER`, `SHINYBLACK`, `G15GREENTRANSITIONS`) and the name Meta shows for it.
 */
// Saved under these names: a field renamed is a setting lost.
@Serializable
data class GlassesLook(
    val style: String?,
    val styleName: String?,
    val color: String?,
    val colorName: String?,
    val lens: String?,
    val lensName: String?,
    val size: String?,
)

/** The lenses the person may choose, as codes the stage tints, with their names. */
val LENS_NAMES: Map<String, Int> = linkedMapOf(
    "BLUE" to R.string.glasses_lens_blue,
    "G15GREEN" to R.string.glasses_lens_green,
    "GRAPHITE" to R.string.glasses_lens_graphite,
    "CLEAR" to R.string.glasses_lens_clear,
)
