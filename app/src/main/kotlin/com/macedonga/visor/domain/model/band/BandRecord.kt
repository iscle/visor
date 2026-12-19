package com.macedonga.visor.domain.model.band

/** A Neural Band this phone owns: where it is, the key its lease hints name, the Display it goes with, and its own owner key. */
data class BandRecord(val serial: String, val address: String, val publicKey: ByteArray?, val glasses: String?, val key: ByteArray? = null) {
    override fun equals(other: Any?): Boolean =
        other is BandRecord && serial == other.serial && address == other.address && glasses == other.glasses &&
            publicKey.contentEquals(other.publicKey) && key.contentEquals(other.key)

    override fun hashCode(): Int = serial.hashCode()
}
