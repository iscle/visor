package com.macedonga.visor.domain.model.glasses

/** svc100 (peer_build_info) device identity: build fingerprint and serial. */
data class PeerBuildInfo(
    val build: String,
    val serial: String,
    val deviceUuid: String = "",
    val codeName: String = "",
    /** The wearables release version (field 9), e.g. 129.0.0.218.272: the store asks by it. */
    val wearablesRelease: String = "",
    /** The classic (BR/EDR) address (field 6), as AA:BB:CC:DD:EE:FF. */
    val classicAddress: String = "",
) {
    /**
     * The firmware as Meta names its releases: "v126.0" for 126.0.0.0.0, the trailing zeros dropped. Without a release
     * version, the fingerprint's build id; the whole fingerprint when it names none.
     */
    fun firmware(): String {
        val parts = wearablesRelease.trim().removePrefix("v").removePrefix("V").split('.')
        if (parts.first().isEmpty() || parts.any { p -> p.isEmpty() || !p.all(Char::isDigit) }) return buildId() ?: build
        val kept = parts.dropLastWhile { it == "0" }
        return "v" + (if (kept.size >= 2) kept else (kept + listOf("0", "0")).take(2)).joinToString(".")
    }

    /** The build id the fingerprint ends in (7929670053001290), shown beside the release; null when it names none. */
    fun buildId(): String? = build.parseBuild()?.firmware?.ifEmpty { null }
}

/** A build fingerprint's parts, "Meta/<product>/<device>:14/<id>/<firmware>:<type>/release-keys"; [device] lowercase. */
data class Fingerprint(val product: String, val device: String, val firmware: String, val type: String) {
    /** The device type Meta's update and pack servers know the glasses by. */
    val otaType: String get() = "ota.$product.$type"
}

/** Null without a fingerprint or for one too short to name the device; a missing firmware part reads empty. */
fun String?.parseBuild(): Fingerprint? {
    val parts = this?.split('/')?.takeIf { it.size > 2 } ?: return null
    val release = parts.getOrNull(4)
    return Fingerprint(
        product = parts[1],
        device = parts[2].substringBefore(':').lowercase(),
        firmware = release?.substringBefore(':').orEmpty(),
        type = release?.substringAfter(':', "user").orEmpty(),
    )
}

/** The Meta app's product ids by the device codename a build fingerprint names. */
private val PRODUCT_IDS = mapOf(
    "stella" to 257, "hammerhead" to 258, "greatwhite" to 259, "zebra" to 262, "lager" to 263, "mako" to 264,
    "pylades" to 265, "greathammerhead" to 266, "topaz" to 267, "orca" to 268, "oatmeal" to 269, "diamond" to 514,
    "colada" to 770, "tiki" to 771, "swiftlet" to 1537, "ithaca" to 1538, "amethyst" to 1793, "solvang" to 2049,
)

fun String?.productId(): Int? = this.parseBuild()?.device?.let { PRODUCT_IDS[it] }

// Meta Ray-Ban Display.
private val DISPLAY_PRODUCTS = setOf(259, 270, 271)

fun Int?.isDisplayProduct(): Boolean = this in DISPLAY_PRODUCTS

/** The name Meta sells a model under, for the product ids Visor has seen named; null for the others. */
fun Int?.productName(): String? = when {
    this == 257 -> "Ray-Ban Stories"
    this.isDisplayProduct() -> "Meta Ray-Ban Display"
    this == 264 -> "Oakley Meta Vanguard"
    this == 265 -> "Oakley Meta HSTN"
    this == 266 -> "Ray-Ban Meta (Gen 2)"
    this == 262 -> "Ray-Ban Meta (Gen 3)"
    else -> null
}

// Audio-only glasses: orca refuses the captures service and Wi-Fi (#80).
private val NO_CAMERA_PRODUCTS = setOf(268)

/** Whether glasses of this product play a sound to be found: only the cellular model serves find-my, as Meta's app checks. */
fun Int?.playsFindMySound(): Boolean = this == CELLULAR_PRODUCT

/** Meta's glasses with their own mobile internet. */
const val CELLULAR_PRODUCT = 2049

/** False for glasses with no camera; true when the product is not known. */
fun Int?.hasCamera(): Boolean = this !in NO_CAMERA_PRODUCTS

/** Whether a build fingerprint is a Meta Ray-Ban Display's. */
fun String?.isDisplayBuild(): Boolean = this.productId().isDisplayProduct()
