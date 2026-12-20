package com.macedonga.visor.data.glasses.protocol

import com.macedonga.visor.domain.util.Wire

/**
 * svc151, cam_control: rules for the Display's context awareness manager, which decides which peers in its manifest it
 * links to and with what lease. Sent fire and forget on a channel opened for it, as the Meta app sends them.
 */
object CamControl {
    const val SERVICE = 151
    const val OVERRIDE_RULE = 1

    // Scope state.
    const val SCOPE_DISCONNECTED = 1
    const val SCOPE_LOW = 2

    const val SCOPE_RELAY = 5

    // Device family.
    const val FAMILY_SMART_GLASSES = 1
    const val FAMILY_AR_GLASSES = 2
    private const val FAMILY_INPUT = 6L

    /**
     * CamOverrideRule {1 these glasses, on body; 2 the input device whose key hint is [peerHint]; 3 [scope]}, its rule
     * type TEMPORARY (0) left out. With LOW it is the rule the Meta app sends when a band is moved to a pair of glasses.
     */
    fun bandRule(peerHint: ByteArray, scope: Int = SCOPE_LOW, onBody: Boolean = true, glassesFamily: Int = FAMILY_SMART_GLASSES): ByteArray = Wire.message {
        message(1) {
            family(glassesFamily.toLong())
            if (onBody) varint(6, 1)
        }
        message(2) {
            family(FAMILY_INPUT)
            bytes(8, peerHint)
        }
        varint(3, scope.toLong())
    }

    // DeviceMatch field 1, a packed repeated enum.
    private fun Wire.Writer.family(value: Long) = bytes(1, Wire.encodeVarint(value))
}
