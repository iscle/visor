package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import android.provider.CallLog
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.proto.meta.communicate.LoadCallLogRequest
import com.macedonga.visor.data.proto.meta.communicate.callLog
import com.macedonga.visor.data.proto.meta.communicate.loadCallLogResponse
import com.macedonga.visor.data.proto.meta.wearable.phonebooksync.PhoneBookSyncRequest
import com.macedonga.visor.data.proto.meta.wearable.phonebooksync.phoneBookSyncResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The phone's recent calls, asked for twice by the Display:
 *
 * - svc11006, phone_book_sync, by its telephony service, on connect, after a call and now and then. Told the phone is
 *   Android, it keeps the call log from the answer; an iPhone it would read over PBAP instead. The call log is JSON, a
 *   list of {"cType": "CDEntryAdd", "id", "entry": {id, cachedName, phoneNumber, type, dateEpochMilliseconds,
 *   durationSeconds}} with the type by name (INCOMING, OUTGOING, MISSED, ...).
 * - svc70 LoadCallLogRequest, by the Phone app once per provider. The phone's own calls (provider 3) come from the call
 *   log; the other providers get an empty list, as the Meta app gives when it has no handler.
 */
@Singleton
class PhoneCalls @Inject constructor(
    @ApplicationContext private val context: Context,
    private val requests: DefaultRequestLogRepository,
    log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Calls") { log.add("Calls: failed: $it") }

    private data class Call(
        val id: Long,
        val name: String?,
        val number: String?,
        val type: Int,
        val date: Long,
        val duration: Long,
        val video: Boolean,
        // The SIM's phone account, which Meta's app sends as the call's thread.
        val account: String? = null,
    )

    @Serializable
    private class Added(val cType: String = "CDEntryAdd", val id: String, val entry: Entry)

    @Serializable
    private class Entry(
        val id: Long,
        val cachedName: String?,
        val phoneNumber: String?,
        val type: String,
        val dateEpochMilliseconds: Long,
        val durationSeconds: Long,
    )

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.messageType != MT_SYNC_REQUEST || message.info.flags.isClosed) return
        val requestId =
            runCatching { PhoneBookSyncRequest.parseFrom(message.payload).requestId }.getOrDefault("")
        val reply = DataXConnection.mirror(message.info.channelId)
        scope.launch {
            val id = requests.start("calls://sync", GlassesRequest.FROM_CALLS)
            try {
                val calls =
                    if (context.allows(Manifest.permission.READ_CALL_LOG)) recent(MAX_CALLS) else null
                val log = calls?.map {
                    Added(
                        id = it.date.toString(),
                        entry = Entry(
                            it.id,
                            it.name,
                            it.number,
                            typeName(it.type),
                            it.date,
                            it.duration
                        )
                    )
                }
                val body = phoneBookSyncResponse {
                    this.requestId = requestId
                    serializedCallLog = if (log != null) NULLS_TOLD.encodeToString(log) else ""
                    errorCodeValue = if (calls != null) SUCCESS else NO_PERMISSION
                    companionPhoneOsType = OS_ANDROID
                }.toByteArray()
                connection.send(reply, body, messageType = MT_SYNC_RESPONSE)
                if (calls != null) requests.finish(
                    id,
                    "${calls.size} calls",
                    failed = false,
                    bytes = body.size.toLong()
                )
                else requests.finish(id, "call history not allowed", failed = true)
            } catch (e: Exception) {
                requests.finish(id, "failed: ${e.message}", failed = true)
            }
        }
    }

    /** svc70 type 11, from [PhoneMessages]: [reply] is the request's mirror channel. */
    fun loadCallLog(request: LoadCallLogRequest, reply: Int, mux: DataXConnection) {
        scope.launch {
            val provider = request.providerValue
            val id = requests.start("calls://recent/$provider", GlassesRequest.FROM_CALLS)
            try {
                val count =
                    request.count.takeIf { it > 0 }?.coerceAtMost(MAX_CALLS) ?: DEFAULT_RECENT
                val native = provider == GlassesNotification.PROVIDER_NATIVE
                val allowed = context.allows(Manifest.permission.READ_CALL_LOG)
                val calls =
                    if (native && allowed) recent(count) else emptyList()
                val body = loadCallLogResponse {
                    requestId = request.requestId
                    for (c in calls) callLogs += callLog {
                        if (!c.name.isNullOrEmpty()) name = c.name
                        callTimestampMs = c.date
                        callTypeValue = wireType(c.type)
                        if (!c.number.isNullOrEmpty()) phoneNumber = c.number
                        if (!c.account.isNullOrEmpty()) threadId = c.account
                        if (c.video) isVideo = true
                    }
                }.toByteArray()
                mux.send(reply, body, messageType = MT_LOAD_CALL_LOG_RESPONSE)
                val outcome = when {
                    !native -> "not the phone's, none"
                    !allowed -> "call history not allowed"
                    else -> "${calls.size} calls"
                }
                requests.finish(
                    id,
                    outcome,
                    failed = native && !allowed,
                    bytes = body.size.toLong()
                )
            } catch (e: Exception) {
                requests.finish(id, "failed: ${e.message}", failed = true)
            }
        }
    }

    private fun recent(count: Int): List<Call> {
        val calls = ArrayList<Call>()
        val columns = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.FEATURES,
            CallLog.Calls.PHONE_ACCOUNT_ID,
        )
        val uri = CallLog.Calls.CONTENT_URI.buildUpon()
            .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, count.toString()).build()
        context.contentResolver.query(uri, columns, null, null, "${CallLog.Calls.DATE} DESC")
            ?.use { c ->
                while (c.moveToNext() && calls.size < count) {
                    calls += Call(
                        c.getLong(0),
                        c.getString(1),
                        c.getString(2),
                        c.getInt(3),
                        c.getLong(4),
                        c.getLong(5),
                        c.getInt(6) and CallLog.Calls.FEATURES_VIDEO != 0,
                        c.getString(7),
                    )
                }
            }
        return calls
    }

    private fun typeName(type: Int): String = when (type) {
        CallLog.Calls.INCOMING_TYPE -> "INCOMING"
        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
        CallLog.Calls.MISSED_TYPE -> "MISSED"
        CallLog.Calls.VOICEMAIL_TYPE -> "VOICEMAIL"
        CallLog.Calls.REJECTED_TYPE -> "REJECTED"
        CallLog.Calls.BLOCKED_TYPE -> "BLOCKED"
        CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "ANSWERED_EXTERNALLY"
        else -> "UNKNOWN"
    }

    // A voicemail or rejected call shows as missed, as the Meta app sends it.
    private fun wireType(type: Int): Int = when (type) {
        CallLog.Calls.INCOMING_TYPE -> 1
        CallLog.Calls.OUTGOING_TYPE -> 2
        CallLog.Calls.MISSED_TYPE, CallLog.Calls.VOICEMAIL_TYPE, CallLog.Calls.REJECTED_TYPE -> 3
        else -> 0
    }

    companion object {
        const val SVC = 11006

        // A call without a name or number says so with a null, not by leaving the key out.
        private val NULLS_TOLD = Json(VisorJson) { explicitNulls = true }
        private const val MT_SYNC_REQUEST = 1
        private const val MT_SYNC_RESPONSE = 2
        private const val MT_LOAD_CALL_LOG_RESPONSE = 12
        private const val SUCCESS = 0
        private const val NO_PERMISSION = 1
        private const val OS_ANDROID = 1
        private const val MAX_CALLS = 100
        private const val DEFAULT_RECENT = 15
    }
}
