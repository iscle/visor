package com.macedonga.visor.data.identity

import com.macedonga.visor.data.log.DefaultEventLogRepository
import javax.inject.Inject
import javax.inject.Singleton

/** How the last svc36 trust with the glasses of [serial] went. */
data class TrustRecord(
    val serial: String,
    /** The glasses accepted this phone's credential. */
    val txOk: Boolean,
    /** The glasses sent their own. */
    val rxOk: Boolean,
    /** Theirs checked out against the keys kept at setup. */
    val rxVerified: Boolean,
) {
    val complete: Boolean get() = txOk && rxOk
}

/** What svc36 trust showed on the main link, for whoever must not hand the user's tokens to an untrusted one. */
@Singleton
class TrustLedger @Inject constructor(
    private val log: DefaultEventLogRepository,
    private val store: DefaultOwnedPairsRepository,
) {
    @Volatile
    var last: TrustRecord? = null
        private set

    fun record(record: TrustRecord) {
        last = record
        note("txOk=${record.txOk} rxOk=${record.rxOk} rxVerified=${record.rxVerified}")
    }

    fun note(text: String) = log.add("Trust: $text")

    /**
     * Whether the link to [serial] may carry the user's tokens: once the glasses took our credential there. Their own
     * credential is not required yet: its check is untried on hardware. With no trust recorded it may, as before.
     */
    fun mayCarrySecrets(serial: String?, what: String): Boolean {
        val trust = last?.takeIf { it.serial == serial }
        return when {
            trust == null -> {
                note("no trust recorded for this link; sending $what as before")
                true
            }

            !trust.txOk -> {
                note("trust did not complete (txOk=${trust.txOk} rxOk=${trust.rxOk}); $what not sent")
                false
            }

            else -> {
                if (!trust.rxOk || !trust.rxVerified) note("the glasses' own credential is not verified; sending $what")
                true
            }
        }
    }

    /** Keeps the glasses' EC key from a MANIFEST_KEY for [serial], when none is kept yet. */
    suspend fun keepDeviceEcKey(serial: String, key: ByteArray) {
        val kept = store.update(serial) { if (it.devicePublicKey == null) it.copy(devicePublicKey = key) else it }
        note(if (kept) "kept the device EC key from MANIFEST_KEY" else "MANIFEST_KEY: a key is kept already, or the pair is gone")
    }
}
