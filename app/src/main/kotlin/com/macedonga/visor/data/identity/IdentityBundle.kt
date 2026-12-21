package com.macedonga.visor.data.identity

/** What the app knows about one identity. */
data class IdentityBundle(
    /** The owner key, PEM encoded. */
    val privateKeyPem: ByteArray,
    val glassesAddress: String,
    val serial: String,
    val createdAt: String,
    /** How this pair was set up: `change-owner` or `band`. */
    val provenance: String,
    val state: String,
    /**
     * The glasses' key as Meta's final receipt names it (`additional_data.device_ec_public_key`), 64 raw bytes: the
     * key their constellation manifest lists them by. Null for pairs set up before Visor kept it.
     */
    val devicePublicKey: ByteArray? = null,
    /** The device certificate (DER) the glasses gave at setup: its key signs their svc36 0x1000. Null for older pairs. */
    val deviceCertificate: ByteArray? = null,
    /** `additional_data.device_ec_kdk` in Meta's final receipt, as sent. Null when Meta sent none. */
    val deviceEcKdk: String? = null,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IdentityBundle) return false
        return privateKeyPem.contentEquals(other.privateKeyPem) &&
            glassesAddress == other.glassesAddress &&
            serial == other.serial &&
            createdAt == other.createdAt &&
            provenance == other.provenance &&
            state == other.state &&
            devicePublicKey.contentEquals(other.devicePublicKey) &&
            deviceCertificate.contentEquals(other.deviceCertificate) &&
            deviceEcKdk == other.deviceEcKdk
    }

    override fun hashCode(): Int {
        var result = privateKeyPem.contentHashCode()
        result = 31 * result + glassesAddress.hashCode()
        result = 31 * result + serial.hashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + provenance.hashCode()
        result = 31 * result + state.hashCode()
        result = 31 * result + devicePublicKey.contentHashCode()
        result = 31 * result + deviceCertificate.contentHashCode()
        result = 31 * result + deviceEcKdk.hashCode()
        return result
    }

    /** Deliberately says nothing about the key. */
    override fun toString(): String =
        "IdentityBundle(serial=$serial, address=$glassesAddress, state=$state, " +
            "provenance=$provenance, key=${privateKeyPem.size}B)"
}
