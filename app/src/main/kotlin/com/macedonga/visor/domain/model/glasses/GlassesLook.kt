package com.macedonga.visor.domain.model.glasses

/**
 * How a pair looks, as Meta's records have it: the frame's style and colour and the lenses, each a code
 * (`WAYFARER`, `SHINYBLACK`, `G15GREENTRANSITIONS`) and the name Meta shows for it.
 */
data class GlassesLook(
    val style: String?,
    val styleName: String?,
    val color: String?,
    val colorName: String?,
    val lens: String?,
    val lensName: String?,
    val size: String?,
)
