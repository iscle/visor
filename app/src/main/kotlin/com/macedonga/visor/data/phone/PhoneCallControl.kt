package com.macedonga.visor.data.phone

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.proto.meta.communicate.AnswerIncomingCallRequest
import com.macedonga.visor.data.proto.meta.communicate.CallState
import com.macedonga.visor.data.proto.meta.communicate.CommsHealthRequest
import com.macedonga.visor.data.proto.meta.communicate.CommunicateProvider
import com.macedonga.visor.data.proto.meta.communicate.OutgoingCallRequest
import com.macedonga.visor.data.proto.meta.communicate.answerIncomingCallResponse
import com.macedonga.visor.data.proto.meta.communicate.callState
import com.macedonga.visor.data.proto.meta.communicate.commsHealthResponse
import com.macedonga.visor.data.proto.meta.communicate.getCallStatesResponse
import com.macedonga.visor.data.proto.meta.communicate.outgoingCallResponse
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * svc70 call control, beside the texts: placing and answering a call, the call state and the comms health. The other
 * listeners get the ack they wait for: 6 by 15, 13 by 14, 22 by 36. Cellular calls (provider 3) go through Telecom, and
 * WhatsApp calls open the contact's WhatsApp call row; any other provider is refused.
 */
@Singleton
class PhoneCallControl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val companion: CompanionDevice,
    private val requests: DefaultRequestLogRepository,
    private val log: DefaultEventLogRepository,
) {
    suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_CALL_STATE_REQUEST -> callState(reply, connection)
            MT_OUTGOING_CALL_REQUEST -> outgoing(
                runCatching { OutgoingCallRequest.parseFrom(message.payload) }.getOrNull()
                    ?: return, reply, connection
            )

            MT_ANSWER_INCOMING_CALL_REQUEST -> answer(runCatching {
                AnswerIncomingCallRequest.parseFrom(
                    message.payload
                )
            }.getOrNull() ?: return, reply, connection)

            MT_COMMS_HEALTH_REQUEST -> commsHealth(runCatching {
                CommsHealthRequest.parseFrom(
                    message.payload
                )
            }.getOrNull() ?: return, reply, connection)

            MT_CALL_ENGINE_SUBSCRIPTION -> send(
                "calls://engine/subscribe",
                reply,
                connection,
                MT_CALL_ENGINE_SUBSCRIPTION_ACK,
                ByteArray(0),
                "call engine subscription acknowledged"
            )

            MT_OUTGOING_ERROR_LISTENER -> send(
                "calls://errors/subscribe",
                reply,
                connection,
                MT_OUTGOING_ERROR_LISTENER_ACK,
                ByteArray(0),
                "call error listener acknowledged"
            )

            MT_CALLING_SVC_SUBSCRIBE -> send(
                "calls://svc/subscribe",
                reply,
                connection,
                MT_CALLING_SVC_ACK,
                ByteArray(0),
                "calling service state acknowledged"
            )
        }
    }

    /** CallState on the phone's own line: ringing in as RINGING_INBOUND, a call under way as ACTIVE, else none. */
    @Suppress("DEPRECATION")
    private suspend fun callState(reply: Int, mux: DataXConnection) {
        if (!context.allows(Manifest.permission.READ_PHONE_STATE)) {
            return send(
                STATE_URL,
                reply,
                mux,
                MT_CALL_STATE_RESPONSE,
                ByteArray(0),
                "phone state not allowed",
                failed = true
            )
        }
        val state =
            runCatching { context.getSystemService(TelephonyManager::class.java)?.callState }.getOrNull()
        val entry = when (state) {
            TelephonyManager.CALL_STATE_RINGING -> CallState.State.RINGING_INBOUND
            TelephonyManager.CALL_STATE_OFFHOOK -> CallState.State.ACTIVE
            else -> null
        }
        val body = getCallStatesResponse {
            if (entry != null) callStates += callState {
                callID = CELLULAR_CALL_ID
                provider = CommunicateProvider.NATIVE
                this.state = entry
            }
        }
        send(
            STATE_URL,
            reply,
            mux,
            MT_CALL_STATE_RESPONSE,
            body.toByteArray(),
            if (entry == null) "no call" else "call state $entry"
        )
    }

    private suspend fun outgoing(request: OutgoingCallRequest, reply: Int, mux: DataXConnection) {
        val provider = request.providerValue
        val (result, error) = when (provider) {
            GlassesNotification.PROVIDER_NATIVE -> placeCall(request.calleeId)
            GlassesNotification.PROVIDER_WHATSAPP -> startWhatsApp(request.calleeId)
            else -> RESULT_UNKNOWN to "Calls on this provider are not supported"
        }
        val body = outgoingCallResponse {
            requestId = request.requestId
            this.resultValue = result
            error?.let { errorDetail = it }
        }.toByteArray()
        send(
            "calls://outgoing/$provider",
            reply,
            mux,
            MT_OUTGOING_CALL_RESPONSE,
            body,
            error ?: "call started",
            failed = result != RESULT_OK
        )
    }

    /** A cellular call to [number], as the glasses' own requests place it: null when it started, else why not. */
    fun call(number: String): String? = placeCall(number).second

    /** A WhatsApp call to the contact that owns [number]: null when it started, else why not. */
    fun whatsAppCall(number: String): String? = startWhatsApp(number).second

    /** Telecom takes the call; the call itself rides HFP to the glasses. */
    @SuppressLint("MissingPermission") // checked with allows(), and a refusal is caught
    private fun placeCall(number: String): Pair<Int, String?> {
        if (!context.allows(Manifest.permission.CALL_PHONE)) return ERROR_PERMISSION to "Call permission is not allowed in Visor"
        if (number.isBlank()) return RESULT_UNKNOWN to "No number to call"
        return try {
            val telecom = requireNotNull(context.getSystemService(TelecomManager::class.java))
            val extras = Bundle().apply {
                simFor(telecom)?.let {
                    putParcelable(
                        TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE,
                        it
                    )
                }
            }
            telecom.placeCall(Uri.fromParts("tel", number, null), extras)
            RESULT_OK to null
        } catch (e: Exception) {
            RESULT_UNKNOWN to (e.message ?: e.toString())
        }
    }

    /**
     * With two SIMs and none set for calls, the phone asks on its screen, which the wearer may not see: the SIM of the
     * last call made goes instead. Null to leave it to the phone.
     */
    @SuppressLint("MissingPermission") // checked with allows()
    private fun simFor(telecom: TelecomManager): PhoneAccountHandle? = runCatching {
        if (!context.allows(Manifest.permission.READ_PHONE_STATE) || !context.allows(Manifest.permission.READ_CALL_LOG)) return null
        if (telecom.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL) != null) return null
        val sims = telecom.callCapablePhoneAccounts.takeIf { it.size > 1 } ?: return null
        val last = context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME, CallLog.Calls.PHONE_ACCOUNT_ID),
            "${CallLog.Calls.TYPE} = ${CallLog.Calls.OUTGOING_TYPE}",
            null,
            "${CallLog.Calls.DATE} DESC",
        )?.use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null } ?: return null
        sims.firstOrNull { it.componentName.flattenToString() == last.first && it.id == last.second }
    }.getOrNull()

    /** Android has no call API for WhatsApp, so this opens the contact's WhatsApp call row, which starts the call. */
    private fun startWhatsApp(number: String): Pair<Int, String?> {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return ERROR_PERMISSION to "Contacts permission is not allowed in Visor"
        if (!companion.mayOpenApps()) return RESULT_UNKNOWN to "Visor cannot open WhatsApp from the background"
        val row = whatsAppRow(number) ?: return RESULT_UNKNOWN to "No WhatsApp call for this number"
        val intent = Intent(
            Intent.ACTION_VIEW,
            ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, row)
        ).setPackage(WHATSAPP_PACKAGE)
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            RESULT_OK to null
        } catch (e: Exception) {
            RESULT_UNKNOWN to (e.message ?: e.toString())
        }
    }

    /** The data row holding the WhatsApp call of the contact that owns [number]. */
    private fun whatsAppRow(number: String): Long? {
        if (number.isBlank()) return null
        val contact = context.contentResolver.query(
            Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number)
            ),
            arrayOf(ContactsContract.PhoneLookup._ID), null, null, null,
        )?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        return context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(contact.toString(), WHATSAPP_CALL),
            null,
        )?.use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    /** The ringing cellular call is taken. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission") // checked with allows(), and a refusal is caught
    private suspend fun answer(
        request: AnswerIncomingCallRequest,
        reply: Int,
        mux: DataXConnection
    ) {
        val provider = request.provider
        val error = when {
            provider != CommunicateProvider.NATIVE -> "Answering on this provider is not supported"
            !context.allows(Manifest.permission.ANSWER_PHONE_CALLS) || !context.allows(Manifest.permission.READ_PHONE_STATE) ->
                "Call permission is not allowed in Visor"

            !ringing() -> "No ringing call"
            else -> try {
                requireNotNull(context.getSystemService(TelecomManager::class.java)).acceptRingingCall()
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }
        val body = answerIncomingCallResponse {
            requestId = request.requestId
            success = error == null
        }.toByteArray()
        send(
            "calls://answer/$provider",
            reply,
            mux,
            MT_ANSWER_INCOMING_CALL_RESPONSE,
            body,
            error ?: "call answered",
            failed = error != null
        )
    }

    private suspend fun commsHealth(request: CommsHealthRequest, reply: Int, mux: DataXConnection) {
        val now = System.currentTimeMillis()
        val network = if (networkUp()) SIGNAL_PASS else SIGNAL_FAIL
        val bluetooth = if (bluetoothOn()) SIGNAL_PASS else SIGNAL_FAIL
        val body = commsHealthResponse {
            requestId = request.requestId
            hasState = true
            this.networkConnectedValue = network
            this.bluetoothEnabledValue = bluetooth
            networkUpdatedAtMs = now
            updatedAtMs = now
        }.toByteArray()
        val outcome = "network ${signal(network)}, bluetooth ${signal(bluetooth)}"
        send(
            "calls://health",
            reply,
            mux,
            MT_COMMS_HEALTH_RESPONSE,
            body,
            outcome,
            failed = network == SIGNAL_FAIL || bluetooth == SIGNAL_FAIL
        )
    }

    @Suppress("DEPRECATION")
    private fun ringing(): Boolean = runCatching {
        context.getSystemService(TelephonyManager::class.java)?.callState == TelephonyManager.CALL_STATE_RINGING
    }.getOrDefault(false)

    private fun networkUp(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun bluetoothOn(): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private suspend fun send(
        url: String,
        reply: Int,
        mux: DataXConnection,
        type: Int,
        body: ByteArray,
        outcome: String,
        failed: Boolean = false
    ) {
        val id = requests.start(url, GlassesRequest.FROM_CALLS)
        // The glasses may have closed the channel by now; the answer is theirs to miss.
        runSuspendCatching { mux.send(reply, body, messageType = type) }
        requests.finish(id, outcome, failed, bytes = body.size.toLong())
        if (failed || type == MT_OUTGOING_CALL_RESPONSE || type == MT_ANSWER_INCOMING_CALL_RESPONSE) log.add(
            "Calls: $outcome"
        )
    }

    private fun signal(value: Int) = if (value == SIGNAL_PASS) "pass" else "fail"

    companion object {
        /** The types this class answers. PhoneMessages hands them here before its own checks. */
        val TYPES = setOf(
            MT_CALL_STATE_REQUEST,
            MT_OUTGOING_CALL_REQUEST,
            MT_CALL_ENGINE_SUBSCRIPTION,
            MT_OUTGOING_ERROR_LISTENER,
            MT_CALLING_SVC_SUBSCRIBE,
            MT_ANSWER_INCOMING_CALL_REQUEST,
            MT_COMMS_HEALTH_REQUEST,
        )
        private const val MT_CALL_STATE_REQUEST = 3
        private const val MT_OUTGOING_CALL_REQUEST = 4
        private const val MT_CALL_ENGINE_SUBSCRIPTION = 6
        private const val MT_CALL_STATE_RESPONSE = 9
        private const val MT_OUTGOING_CALL_RESPONSE = 10
        private const val MT_OUTGOING_ERROR_LISTENER = 13
        private const val MT_OUTGOING_ERROR_LISTENER_ACK = 14
        private const val MT_CALL_ENGINE_SUBSCRIPTION_ACK = 15
        private const val MT_ANSWER_INCOMING_CALL_REQUEST = 38
        private const val MT_ANSWER_INCOMING_CALL_RESPONSE = 39
        private const val MT_CALLING_SVC_SUBSCRIBE = 22
        private const val MT_CALLING_SVC_ACK = 36
        private const val MT_COMMS_HEALTH_REQUEST = 59
        private const val MT_COMMS_HEALTH_RESPONSE = 60
        private const val RESULT_OK = 1
        private const val ERROR_PERMISSION = 4
        private const val RESULT_UNKNOWN = 12
        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val WHATSAPP_CALL = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
        private const val CELLULAR_CALL_ID = "cellular"
        private const val STATE_URL = "calls://state"
        private const val SIGNAL_PASS = 1
        private const val SIGNAL_FAIL = 2
    }
}
