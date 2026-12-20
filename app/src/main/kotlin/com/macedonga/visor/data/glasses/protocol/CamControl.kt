package com.macedonga.visor.data.glasses.protocol

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.camcontrol.camOverrideRule
import com.macedonga.visor.data.proto.camcontrol.deviceMatch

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
    private const val FAMILY_INPUT = 6

    /**
     * The rule for the input device whose key hint is [peerHint] on these glasses. With LOW it is the rule the Meta app
     * sends when a band is moved to a pair of glasses.
     */
    fun bandRule(peerHint: ByteArray, scope: Int = SCOPE_LOW, onBody: Boolean = true, glassesFamily: Int = FAMILY_SMART_GLASSES): ByteArray = camOverrideRule {
        glasses = deviceMatch {
            family += glassesFamily
            if (onBody) this.onBody = true
        }
        peer = deviceMatch {
            family += FAMILY_INPUT
            peerKeyHint = peerHint.toByteString()
        }
        this.scope = scope
    }.toByteArray()
}
