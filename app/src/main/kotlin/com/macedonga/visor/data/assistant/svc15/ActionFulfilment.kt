package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.Handset
import com.macedonga.visor.data.assistant.asBytes
import com.macedonga.visor.data.assistant.asStruct
import com.macedonga.visor.data.assistant.asText
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.domain.util.LooseInt
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/**
 * ev55 ActionFulfillmentRequest {1 action: RuntimeVoiceActionMessage {1 interactionId, 2 assistantServerResponse,
 * 3 clientContractId, 4 customOutput}}: an action the glasses leave to the phone (useRemoteActionFulfillment). Visor
 * carries out the one it can, the Meta app's create-call contract, with the phone's own [handset]; it refuses the rest.
 * The answer is ev67 ActionFulfillmentResponse {1 interactionId, 2 success, 3 errorMessage}.
 */
internal class ActionFulfilment(private val handset: () -> Handset, private val say: (String) -> Unit) {
    class Outcome(val interaction: String, val contract: String, val success: Boolean, val error: String = "")

    suspend fun fulfil(request: Map<Int, Any?>): Outcome {
        val action = request[1].asStruct()
        val interaction = action[1].asText()
        val contract = action[3].asText()
        if (contract != CREATE_CALL) return Outcome(interaction, contract, false, "Visor cannot carry out contract $contract")
        val call = runCatching { VisorJson.decodeFromString<CreateCall>(output(action[4].asBytes())) }.getOrNull()
            ?: return Outcome(interaction, contract, false, "unreadable call")
        val callee = call.callees.firstOrNull()
            ?: return Outcome(interaction, contract, false, "no one to call")
        val whatsApp = when (call.callProvider) {
            PROVIDER_NATIVE -> false
            PROVIDER_WHATSAPP -> true
            else -> return Outcome(interaction, contract, false, "Visor cannot call on provider ${call.callProvider}")
        }
        // The number labelled as asked, else the first; with none, the name for the phone to look up.
        val number = callee.numbers.firstOrNull { call.typeContact.isNotEmpty() && it.label.equals(call.typeContact, true) }
            ?: callee.numbers.firstOrNull()
        val who = number?.number?.trim()?.ifEmpty { null } ?: callee.name.trim()
        if (who.isEmpty()) return Outcome(interaction, contract, false, "no one to call")
        val done = try {
            handset().call(who, if (number == null) call.typeContact else "", whatsApp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome(interaction, contract, false, e.message.orEmpty())
        }
        say("Call to $who for the glasses: ${done.text}")
        return Outcome(interaction, contract, !done.failed && !done.asked, if (done.failed || done.asked) done.text else "")
    }

    /** ev67's body for [outcome]. */
    fun response(outcome: Outcome): ByteArray = ThriftWriter().str(1, outcome.interaction).bool(2, outcome.success)
        .let { if (outcome.error.isNotEmpty()) it.str(3, outcome.error) else it }.done()

    /** customOutput: base64 of the JSON, as the Meta app writes it, or the JSON itself. */
    private fun output(bytes: ByteArray): String {
        val text = bytes.decodeToString().trim()
        if (text.startsWith("{")) return text
        return Base64.getMimeDecoder().decode(text).decodeToString()
    }

    @Serializable
    private class CreateCall(
        @Serializable(LooseInt::class) val callProvider: Int = 0,
        @Serializable(LooseList::class) val callees: List<Callee> = emptyList(),
        @Serializable(LooseString::class) val typeContact: String = "",
    )

    @Serializable
    private class Callee(
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseList::class) val numbers: List<PhoneNumber> = emptyList(),
    )

    @Serializable
    private class PhoneNumber(
        @Serializable(LooseString::class) val number: String = "",
        @Serializable(LooseString::class) val label: String = "",
    )

    companion object {
        /** The Meta app's create-call contract, with its CreateCallPayload in customOutput. */
        const val CREATE_CALL = "735050963940164"

        // CallProvider: 2 WhatsApp, 3 the phone's own.
        private const val PROVIDER_WHATSAPP = 2
        private const val PROVIDER_NATIVE = 3
    }
}
