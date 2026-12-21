package com.macedonga.visor.data.glasses.protocol

import javax.inject.Inject
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.facebook.wearable.common.constellation.datax.proto.DeviceMatch.Family
import com.macedonga.visor.data.proto.facebook.wearable.common.constellation.datax.proto.camOverrideRule
import com.macedonga.visor.data.proto.facebook.wearable.common.constellation.datax.proto.deviceMatch

/**
 * svc151, cam_control: rules for the Display's context awareness manager, which decides which peers in its manifest it
 * links to and with what lease. Sent fire and forget on a channel opened for it, as the Meta app sends them.
 */
class CamControl @Inject constructor() {
    companion object {
        const val SERVICE = 151
        const val OVERRIDE_RULE = 1

        // Scope state.
        const val SCOPE_DISCONNECTED = 1
        const val SCOPE_LOW = 2

        const val SCOPE_RELAY = 5
    }

    /**
     * The rule for the input device whose key hint is [peerHint] on these glasses. With LOW it is the rule the Meta app
     * sends when a band is moved to a pair of glasses.
     */
    fun bandRule(peerHint: ByteArray, scope: Int = SCOPE_LOW, onBody: Boolean = true, glassesFamily: Family = Family.DEVICE_FAMILY_SMART_GLASSES): ByteArray = camOverrideRule {
        currentDevice = deviceMatch {
            family += glassesFamily
            if (onBody) this.onBody = true
        }
        peerDevice = deviceMatch {
            family += Family.DEVICE_FAMILY_INPUT
            uniquePeer = peerHint.toByteString()
        }
        this.leaseValue = scope
    }.toByteArray()
}
