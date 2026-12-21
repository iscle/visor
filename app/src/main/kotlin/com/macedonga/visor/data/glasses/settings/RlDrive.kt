package com.macedonga.visor.data.glasses.settings

import com.google.flatbuffers.FlexBuffersBuilder
import com.google.protobuf.ByteString
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.facebook.rldrive.core.InternalObject
import com.macedonga.visor.data.proto.facebook.rldrive.core.SyncMessage
import com.macedonga.visor.data.proto.facebook.rldrive.core.internalObject
import com.macedonga.visor.data.proto.facebook.rldrive.core.rLDriveObject
import com.macedonga.visor.data.proto.facebook.rldrive.core.syncMessage
import com.macedonga.visor.data.proto.facebook.rldrive.core.typeData
import com.macedonga.visor.data.proto.meta.rldrive.core.message.RLDriveMessage
import com.macedonga.visor.data.proto.meta.rldrive.core.message.rLDriveMessage
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.Inflater
import javax.inject.Inject
import javax.inject.Singleton

/** svc33, RLDrive: the replicated store the glasses keep their settings in. */
const val SVC_RLDRIVE = 33
const val MT_SYNC_MESSAGE = 1

private const val TYPE_SYNC_MESSAGE = 1
private const val TYPE_CHUNKED_SYNC_MESSAGE = 5
private const val API_VERSION = 1

const val TYPE_KV = "kv"
private val ALL_TYPES = listOf(TYPE_KV, "sync_metadata", "media")

// Our writer id, shaped like the glasses' own (a uuid). Reads claim it at version 0; writes count it up.
const val LOCAL_WRITER = "5f1c0de0-7615-4a0e-9d1e-000000000001"

/** Writer id to version, per object type. */
typealias Versions = Map<String, Map<String, Long>>

/** An object to hand the glasses as another replica of a namespace would: [data] is the type's own encoding. */
class PushObject(val uri: String, val type: String, val data: ByteArray, val deleted: Boolean = false) {
    companion object {
        /** A grant of [permission], such as `android.permission.DEV_MODE`, to [app], for [readNamespace]'s push. */
        fun permission(app: String, permission: String, consent: String): PushObject {
            val b = FlexBuffersBuilder(ByteBuffer.allocate(256), FlexBuffersBuilder.BUILDER_FLAG_SHARE_KEYS)
            val start = b.startMap()
            b.putString("app_package", app)
            b.putString("permission", permission)
            b.putString("user_consent", consent)
            b.endMap(null, start)
            val out = b.finish()
            return PushObject("${app}_$permission", "permission_manifest", ByteArray(out.remaining()).also { out.get(it) })
        }
    }}

/** [raw] is the whole InternalObject as it came, for looking at what this code does not decode. */
class DriveObject(val uri: String, val type: String, val data: String, val deleted: Boolean, val raw: ByteArray = ByteArray(0), val bytes: ByteArray = ByteArray(0))

data class SyncReply(
    val namespace: String,
    val round: Long,
    val terminated: Boolean,
    val requestId: String,
    val versions: Versions,
    val objects: List<DriveObject>,
    // The use case tag of a sync the sender started.
    val usecaseTag: String,
)

/**
 * One SYNC_MESSAGE. We claim [known] (their writers at the versions last seen) plus ourselves at 0:
 * nothing known asks for everything, the versions from last time ask for what changed since.
 */
fun String.syncRequest(
    requestId: String,
    round: Long,
    known: Versions = emptyMap(),
    types: Collection<String> = (ALL_TYPES + known.keys).distinct(),
    // Objects to hand the glasses in round 2, as another replica of the namespace would.
    objects: List<PushObject> = emptyList(),
    terminated: Boolean = false,
    usecaseTag: String = ""): ByteArray {
    val sync = syncMessage {
        for (type in (types + objects.map { it.type }).distinct()) {
            val theirs = known[type].orEmpty()
            val base = theirs[LOCAL_WRITER] ?: 0L
            val mine = if (round == 0L) emptyList() else objects.filter { it.type == type }
            // Each object we add is one step of our writer's counter.
            val own = base + mine.size
            val writers = theirs + (LOCAL_WRITER to (if (round == 0L) 0L else own))
            this.data += typeData {
                for ((writer, version) in writers) this.version[writer] = version.toInt()
                this.typename = type
                mine.forEachIndexed { i, o ->
                    this.objects += internalObject {
                        object_ = rLDriveObject {
                            uri = o.uri
                            this.type = o.type
                            data = o.data.toByteString()
                            if (o.deleted) deleted = true
                        }
                        version[LOCAL_WRITER] = (base + i + 1).toInt()
                    }
                }
            }
        }
        this.round = round.toInt()
        this.requestid = requestId
        apiVersion = API_VERSION
        this.namespace = this@syncRequest
        fromPeerID = LOCAL_WRITER
        if (terminated) this.terminated = true
        if (usecaseTag.isNotEmpty()) this.usecaseTag = usecaseTag
    }
    return rLDriveMessage { typeValue = TYPE_SYNC_MESSAGE; data = sync.toByteString(); this.namespace = this@syncRequest }.toByteArray()

}

/**
 * [message] as the glasses send theirs: whole up to a kilobyte of SyncMessage, beyond that
 * CHUNKED_SYNC_MESSAGE slices tied by an id and counted from 0.
 */
fun ByteArray.rlDriveChunks(max: Int = 1024): List<ByteArray> {
    val outer = RLDriveMessage.parseFrom(this)
    val size = outer.data.size()
    if (size <= max) return listOf(this)
    val id = UUID.randomUUID().toString()
    val starts = 0 until size step max
    return starts.mapIndexed { i, start ->
        rLDriveMessage {
            typeValue = TYPE_CHUNKED_SYNC_MESSAGE
            data = outer.data.substring(start, minOf(start + max, size))
            chunkedSyncRequestId = id
            namespace = outer.namespace
            totalChunksCount = starts.count()
            currentChunkIndex = i
            if (outer.compressed) {
                compressed = true
                uncompressedDataSize = outer.uncompressedDataSize
            }
        }.toByteArray()
    }
}

fun ByteArray.toSyncReply(): SyncReply = RLDriveMessage.parseFrom(this).toSyncReply()

/** The SyncMessage's bytes: inflated (zlib, as Meta's app reads them) when [RLDriveMessage.getCompressed] says so. */
private fun RLDriveMessage.syncBytes(): ByteArray {
    if (!compressed) return data.toByteArray()
    val size = uncompressedDataSize
    require(size in 0..MAX_INFLATED) { "a compressed sync of $size bytes" }
    val out = ByteArray(size.toInt())
    val inflater = Inflater()
    try {
        inflater.setInput(data.toByteArray())
        val got = inflater.inflate(out)
        require(inflater.finished() && got == out.size) { "inflated $got of $size bytes" }
    } finally {
        inflater.end()
    }
    return out
}

private const val MAX_INFLATED = 16L shl 20

private fun RLDriveMessage.toSyncReply(): SyncReply {
    val outer = this
    val sync = SyncMessage.parseFrom(outer.syncBytes())
    val versions = HashMap<String, Map<String, Long>>()
    val objects = ArrayList<DriveObject>()
    for (typeData in sync.dataList) {
        versions[typeData.typename] = typeData.versionMap.mapValues { it.value.toUInt().toLong() }
        for (internal in typeData.objectsList) {
            val obj = internal.`object`
            if (!obj.hasUri()) continue
            objects += DriveObject(obj.uri, obj.type, obj.data.toStringUtf8(), obj.deleted, internal.toByteArray(), obj.data.toByteArray())
        }
    }
    return SyncReply(
        namespace = outer.namespace.ifEmpty { sync.namespace },
        round = sync.round.toLong(),
        terminated = sync.terminated,
        requestId = sync.requestid,
        versions = versions,
        objects = objects,
        usecaseTag = sync.usecaseTag,
    )
}

/**
 * Reassembles chunked replies and hands each whole one to [handler]. A reply over about a kilobyte
 * comes as slices of one serialized SyncMessage.
 */
@Singleton
class RlDriveResponder @Inject constructor() : Responder {

    @Volatile
    var handler: (suspend (SyncReply, DataXConnection) -> Unit)? = null

    /** For the event log: what came that Visor does not take. */
    @Volatile
    var note: ((String) -> Unit)? = null

    private val parts = HashMap<String, MutableMap<Int, ByteString>>()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.messageType != MT_SYNC_MESSAGE) return
        val part = RLDriveMessage.parseFrom(message.payload)
        if (part.typeValue != TYPE_SYNC_MESSAGE && part.typeValue != TYPE_CHUNKED_SYNC_MESSAGE) {
            note?.invoke("RLDrive: a ${part.type} message (type ${part.typeValue}) for \"${part.namespace}\", not taken")
            return
        }
        val whole = assemble(part) ?: return
        val reply = runCatching { whole.toSyncReply() }.getOrElse { e ->
            note?.invoke("RLDrive: a sync for \"${whole.namespace}\" that could not be read: ${e.message}")
            return
        }
        handler?.invoke(reply, connection)
    }

    private fun assemble(part: RLDriveMessage): RLDriveMessage? {
        if (part.typeValue != TYPE_CHUNKED_SYNC_MESSAGE || part.totalChunksCount <= 1) return part
        val chunks = parts.getOrPut(part.chunkedSyncRequestId) { HashMap() }
        chunks[part.currentChunkIndex] = part.data
        if (chunks.size < part.totalChunksCount) return null
        parts.remove(part.chunkedSyncRequestId)
        return rLDriveMessage {
            typeValue = TYPE_SYNC_MESSAGE
            data = ByteString.copyFrom(chunks.toSortedMap().values)
            namespace = part.namespace
            // The whole is compressed, not each slice: the last says so for all.
            compressed = part.compressed
            uncompressedDataSize = part.uncompressedDataSize
        }
    }
}
