package com.macedonga.visor.presentation.stage

import com.macedonga.visor.domain.model.glasses.FrameStyle

/**
 * A frame Visor has a model for, the Meta style codes it covers and the products it is drawn for; with no products, any
 * other. [closedCentreZ] is how far the folded pair's middle moves forward of the open one's.
 */
enum class FrameModel(val asset: String, val styles: Set<String>, val products: Set<Int>, val closedCentreZ: Float) {
    WAYFARER_GEN3("wayfarer_gen3.glb", setOf("wayfarer", "wayfarer_large"), setOf(262), 0.0516f),
    WAYFARER("glasses.glb", setOf("wayfarer", "wayfarer_large"), emptySet(), 0.0569f);

    companion object {
        /** The model a pair of [product] is drawn with. */
        fun forProduct(product: Int?): FrameModel = entries.firstOrNull { product in it.products } ?: WAYFARER
    }
}

/** Whether Visor has a model of [look]'s frame; an unknown look gets the one there is. */
fun FrameStyle?.modelled(): Boolean =
    this?.style?.lowercase()?.let { style -> FrameModel.entries.any { style in it.styles } } ?: true

/** [look]'s material variants, best first: colour and lens, colour and tint, then the finish and tint every model has. */
fun FrameStyle?.variants(): List<String> {
    val color = this?.color?.lowercase()
    val tint = lensTint(this?.lens)
    val finish = if (color?.startsWith("matte") == true) "matte" else "shiny"
    // Havana and other tortoiseshells have their own frame; any other colour gets the black one, shiny or matte.
    val frame = if (color != null && TORTOISE.any { it in color }) "havana" else finish
    return listOfNotNull(
        color?.let { c -> this@variants.lens?.let { "${c}_${it.lowercase()}" } },
        color?.let { "${it}_$tint" },
        "${frame}_$tint",
        "${finish}_$tint",
    ).distinct()
}

private val TORTOISE = listOf("havana", "habana", "tortoise")

/**
 * Lenses as a model can tint them: blues and sapphires blue, G15 and other greens green, clear ones clear, any other
 * dark, Transitions too.
 */
private fun lensTint(lens: String?): String = lens?.lowercase().let {
    when {
        it == null -> "clear"
        "blue" in it || "sapphire" in it -> "blue"
        "g15" in it || "green" in it || "emerald" in it -> "green"
        "transitions" in it -> "graphite"
        it.startsWith("clear") -> "clear"
        else -> "graphite"
    }
}
