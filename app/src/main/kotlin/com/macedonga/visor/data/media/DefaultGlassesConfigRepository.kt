package com.macedonga.visor.data.media

import android.content.Context
import com.google.flatbuffers.FlatBufferBuilder
import com.macedonga.visor.data.flat.MobileConfigTable
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.model.settings.ConfigNote
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.settings.FlagNote
import com.macedonga.visor.domain.model.settings.McParam
import com.macedonga.visor.domain.model.settings.McType
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.settings.GlassesConfigRepository
import com.macedonga.visor.domain.util.LooseInt
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.PlainDouble
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The glasses' MobileConfig: read from a lite bug report, written as a pair of mctables zipped onto airship
 * "mobileconfig". Most switches apply after a restart.
 */
@Singleton
class DefaultGlassesConfigRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val airship: AirshipReceiver,
    private val media: DefaultMediaImportRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : GlassesConfigRepository {
    private val root = File(context.filesDir, "mobileconfig").apply { mkdirs() }

    // Each pair's own folder: their parameter maps differ with their firmware, and a table built on one pair's values
    // must never reach another.
    @Volatile
    private var dir = File(root, connection.pairSerial.value ?: NO_PAIR)
    private val scope = scopes.io("GlassesConfig")
    private val _state = MutableStateFlow(ConfigState())
    override val state: StateFlow<ConfigState> = _state.asStateFlow()

    override suspend fun notes(): Map<String, FlagNote> = withContext(ioDispatcher) {
        runCatching {
            VisorJson.decodeFromString<Map<String, FlagNote>>(
                context.assets.open("mobileconfig_notes.json").bufferedReader()
                    .use { it.readText() })
        }
            .getOrDefault(emptyMap())
    }

    private var schemaHash = ""
    private var counts = IntArray(4)
    private var sessionId = ""
    private var waiting: CompletableDeferred<Boolean>? = null
    private var reading: Deferred<Boolean>? = null
    private var boot: String? = null
    private val writes = Mutex()

    init {
        media.bugReportReader = { take(it) }
        airship.extras += GlassesFiles()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.errors.collect { e ->
                if (e.serviceId != BUG_REPORTER || e.errorId != NOT_SERVED) return@collect
                _state.update { if (it.params.isEmpty()) it.copy(unserved = true) else it }
                waiting?.complete(false)
            }
        }
        scope.launch {
            connection.pairSerial.filterNotNull().distinctUntilChanged().collect { serial ->
                writes.withLock { runCatching { switchTo(serial) } }
            }
        }
    }

    /** The pair's own values, or none yet; what the last pair had stays in its folder. */
    private fun switchTo(serial: String) {
        dir = File(root, serial)
        // Files loose in the root are the first pair's.
        val loose = root.listFiles { f -> f.isFile }.orEmpty()
        if (loose.isNotEmpty() && !dir.exists()) {
            dir.mkdirs()
            loose.forEach { it.renameTo(File(dir, it.name)) }
        }
        dir.mkdirs()
        schemaHash = ""
        counts = IntArray(4)
        sessionId = ""
        boot = null
        _state.value = ConfigState()
        load()
    }

    override fun read(asked: Boolean) {
        readAsync(asked)
    }

    /** [read], waited for: true once the report came in. A second ask joins the read on its way. */
    suspend fun readNow(): Boolean = readAsync().await()

    /** The configuration, read once if it never was, after any photos still to come over; [onRead] hears the read start. True once there is one. */
    suspend fun readOnce(timeoutMs: Long, onRead: () -> Unit): Boolean {
        if (_state.value.params.isNotEmpty()) return true
        if (_state.value.unserved) return false
        withTimeoutOrNull(BRING_OVER_MS) {
            combine(
                media.importing,
                media.fresh
            ) { importing, fresh -> !importing && fresh.isEmpty() }.first { it }
        }
        media.importing.first { !it }
        onRead()
        read()
        return withTimeoutOrNull(timeoutMs) { _state.first { it.params.isNotEmpty() } } != null
    }

    @Synchronized
    private fun readAsync(asked: Boolean = false): Deferred<Boolean> =
        reading?.takeIf { it.isActive } ?: scope.async {
            // AirShield 16 firmware ignores the lite mode and sends the full report, about 5 MB and many minutes over
            // Bluetooth (#122): read there only when the wearer asks.
            val fullOnly = connection.link?.peerAirshieldVersion == FULL_REPORTS_ONLY
            if (fullOnly && !asked) {
                _state.update { if (it.params.isEmpty()) it.copy(unserved = true) else it }
                return@async false
            }
            if (_state.value.unserved && !fullOnly) {
                if (asked) _state.update { it.copy(note = ConfigNote(ConfigNote.Kind.NOT_READ)) }
                return@async false
            }
            val done = CompletableDeferred<Boolean>().also { waiting = it }
            _state.update {
                it.copy(
                    busy = if (fullOnly) ConfigBusy.READING_FULL else ConfigBusy.READING,
                    note = null
                )
            }
            media.requestBugReport(if (fullOnly) null else LITE_REPORT)
            val got =
                withTimeoutOrNull(if (fullOnly) FULL_READ_TIMEOUT_MS else READ_TIMEOUT_MS) { done.await() } == true
            waiting = null
            _state.update {
                it.copy(
                    busy = null,
                    note = if (got) it.note else ConfigNote(ConfigNote.Kind.NOT_READ)
                )
            }
            got
        }.also { reading = it }

    override fun apply(changes: Map<String, McValue>) {
        scope.launch { send(changes) }
    }

    /** [apply], waited for: sent once the glasses have the table, else why it did not go. */
    suspend fun send(changes: Map<String, McValue>): ConfigWrite =
        write(changes, ConfigNote.Kind.SENT)?.let(ConfigWrite::Failed) ?: ConfigWrite.Sent

    override fun preview(changes: Map<String, McValue>): Pair<String, ByteArray> =
        tables(state.value.values + changes)

    override fun restore() {
        val base = state.value.baseline ?: return
        scope.launch { write(base, ConfigNote.Kind.SENT) }
    }

    private suspend fun write(changes: Map<String, McValue>, done: ConfigNote.Kind): String? {
        // A read on its way finishes first: the table goes over what it brings.
        reading?.takeIf { it.isActive }?.await()
        return writes.withLock {
            val s = state.value
            if (s.params.isEmpty()) return@withLock "the glasses' configuration has not been read yet"
            val values = s.values + changes
            _state.update { it.copy(busy = ConfigBusy.SENDING, note = null) }
            val why = runSuspendCatching {
                val (name, zip) = tables(values)
                val sent = CompletableDeferred<String?>()
                connection.submit { mux -> sent.complete(airship.send(mux, NAMESPACE, name, zip).why) }
                withTimeoutOrNull(SEND_TIMEOUT_MS) { sent.await() }
                    ?: if (sent.isCompleted) null else "no link or no answer"
            }.getOrElse { it.message ?: it.toString() }
            if (why == null) {
                if (s.baseline == null) {
                    File(dir, BASELINE).writeText(valuesJson(s.values))
                }
                File(dir, VALUES).writeText(valuesJson(values))
                _state.update {
                    it.copy(
                        values = values,
                        baseline = it.baseline ?: s.values,
                        busy = null,
                        note = ConfigNote(done)
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        busy = null,
                        note = ConfigNote(ConfigNote.Kind.NOT_SENT, why)
                    )
                }
            }
            why
        }
    }

    /**
     * What the glasses send on airship "mobileconfig" themselves: their params map, as the Meta app takes it, raw or
     * in a ParamsFetchContext. Kept as it came, for reading by hand; the bug report's map is the one used.
     */
    private inner class GlassesFiles : ExtraFiles {
        override fun wants(offer: Offer): Boolean = offer.namespace == NAMESPACE

        override fun take(received: Received) {
            received.file.copyTo(File(dir, GLASSES_MAP), overwrite = true)
        }
    }

    /** A bug report zip from the glasses: keep its MobileConfig part. */
    private fun take(zip: File) {
        var found = false
        try {
            val lost = ZipFile(zip).use { z ->
                fun bytes(path: String) =
                    z.getEntry(path)?.let { e -> z.getInputStream(e).use { it.readBytes() } }
                // Newer firmware (AirShield 16) keeps the schema flat, in the same format (#178).
                val merged =
                    bytes("mobileconfig/maps/current/merged_params_map_v4_u0.txt")?.let { m ->
                        bytes("mobileconfig/maps/current/merged_params_names_v4_u0.txt")?.let { m to it }
                    }
                val (map, names) = merged ?: bytes("mobileconfig/params_map_v4_u0.txt")?.let { m ->
                    bytes("mobileconfig/params_names_v4_u0.txt")?.let { m to it }
                } ?: return
                val values = bytes("mobileconfig/current_mc_values.json")
                values?.let {
                    File(dir, VALUES).writeBytes(it)
                    File(dir, REPORTED).writeBytes(it)
                }
                File(dir, MAP).writeBytes(map)
                File(dir, NAMES).writeBytes(names)
                bytes("mobileconfig/session_info.json")?.let { File(dir, SESSION).writeBytes(it) }
                bytes("mobileconfig/current_timestamp.txt")?.let {
                    File(dir, TIMESTAMP).writeText(
                        String(it).trim()
                    )
                }
                boot = bytes("settingsservice/boot_session_id")?.let { String(it).trim() } ?: boot
                values == null
            }
            load()
            _state.update { it.copy(readAt = System.currentTimeMillis(), boot = boot) }
            found = true
            // A reset leaves the glasses on built-in defaults, without what Meta's servers had set (dynamic photos among
            // it); the last values Visor saw go back.
            if (lost && state.value.values.isNotEmpty()) scope.launch {
                write(
                    emptyMap(),
                    ConfigNote.Kind.RESENT
                )
            }
        } finally {
            waiting?.complete(found)
        }
    }

    private fun load() {
        val map = File(dir, MAP).takeIf { it.isFile } ?: return
        val params = parseMap(map.readBytes(), File(dir, NAMES).readText())
        sessionId = File(dir, SESSION).takeIf { it.isFile }
            ?.let { VisorJson.decodeFromString<SessionInfo>(it.readText()).sessionId }.orEmpty()
        val values =
            File(dir, VALUES).takeIf { it.isFile }?.let { parseValues(it.readText()) }.orEmpty()
        val baseline = File(dir, BASELINE).takeIf { it.isFile }?.let { parseValues(it.readText()) }
        val reported = File(dir, REPORTED).takeIf { it.isFile }
        _state.update {
            it.copy(
                values = values,
                params = params,
                baseline = baseline,
                readAt = it.readAt ?: map.lastModified(),
                // Without reported.json, the saved values are the last report's.
                reported = reported?.let { f -> parseValues(f.readText()) } ?: values,
                reportedAt = reported?.lastModified() ?: File(dir, VALUES).takeIf { f -> f.isFile }
                    ?.lastModified(),
            )
        }
    }

    private fun parseMap(map: ByteArray, namesJson: String): Map<String, McParam> {
        val b = ByteBuffer.wrap(map).order(ByteOrder.LITTLE_ENDIAN)
        counts = IntArray(4) { b.getShort(4 + 2 * (3 + it)).toInt() and 0xffff }
        schemaHash = String(map, 30, 32, Charsets.US_ASCII)
        val names = HashMap<Long, String>()
        for (line in VisorJson.decodeFromString<List<String>>(namesJson)) {
            val p = line.split(':')
            val config = p[0].toLong()
            for (k in 2 until p.size - 1 step 2) names[(config shl 12) or p[k].toLong()] =
                "${p[1]}.${p[k + 1]}"
        }
        val out = HashMap<String, McParam>()
        var at = 62
        while (at + 8 <= map.size) {
            val x = b.getLong(at)
            at += 8
            val name = names[((x ushr 44) shl 12) or ((x ushr 32) and 0xfff)] ?: continue
            out[name] = McParam(
                name,
                McType.of(((x ushr 11) and 7).toInt()),
                ((x ushr 16) and 0xffff).toInt(),
                x and 0x400L != 0L
            )
        }
        return out
    }

    /**
     * The archive time in the zip's name. The glasses skip, without a word, any archive whose time is not newer than
     * the last one they took, and they may read the name in their local clock or in UTC. So the time is read in
     * whichever of the two runs ahead, and kept past the last one they reported and the last one Visor sent.
     */
    private fun stamp(): String {
        val now = System.currentTimeMillis()
        val local = TimeZone.getDefault()
        val fmt = SimpleDateFormat(STAMP, Locale.US).apply {
            timeZone = if (local.getOffset(now) > 0) local else TimeZone.getTimeZone("UTC")
        }
        var at = now
        File(dir, TIMESTAMP).takeIf { it.isFile }?.readText()?.trim()
            ?.let { runCatching { fmt.parse(it) }.getOrNull() }
            ?.let { at = maxOf(at, it.time + STALE_MARGIN_MS) }
        File(dir, LAST_STAMP).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            ?.let { at = maxOf(at, it + 1_000) }
        File(dir, LAST_STAMP).writeText(at.toString())
        return fmt.format(Date(at))
    }

    /** Both tables for [values] and the zip the glasses take them in. */
    private fun tables(values: Map<String, McValue>): Pair<String, ByteArray> {
        // Per table: sessionless, sessioned.
        val t = mapOf(true to Slots(), false to Slots())
        for ((name, v) in values) {
            val p = state.value.params[name] ?: continue
            val table = t.getValue(p.sessionless)
            // A value of another type than its param's is left out, as it always was; a double param takes a whole number.
            when (p.type) {
                McType.BOOL -> if (v is McValue.Bool) table.bools[p.slot] = v.value
                McType.INT64 -> if (v is McValue.Int64) table.ints[p.slot] = v.value
                McType.DOUBLE -> when (v) {
                    is McValue.Real -> table.doubles[p.slot] = v.value
                    is McValue.Int64 -> table.doubles[p.slot] = v.value.toDouble()
                    is McValue.Bool, is McValue.Text, is McValue.Raw -> Unit
                }
                McType.STRING -> if (v is McValue.Text) table.strings[p.slot] = v.value
                McType.UNKNOWN -> Unit
            }
        }
        // The glasses drop a table with no value in it. One Meta never filled gets a test param nothing reads, at the
        // value both the firmware and Meta's server give it.
        for ((filler, value) in FILLERS) {
            val p = state.value.params[filler]?.takeIf { it.type == McType.BOOL } ?: continue
            val table = t.getValue(p.sessionless)
            if (table.isEmpty()) table.bools[p.slot] = value
        }
        // The name must be 88 characters, so it needs a session uuid; a pair Meta never synced has none to report.
        if (sessionId.length != 36) {
            sessionId = UUID.randomUUID().toString()
            File(dir, SESSION).writeText(VisorJson.encodeToString(SessionInfo(sessionId)))
        }
        val name = "${stamp()}_${sessionId}_mobileconfig_params_values.zip"
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { z ->
                z.putNextEntry(ZipEntry("sessionless.data/")); z.closeEntry()
                z.putNextEntry(ZipEntry("params.data/")); z.closeEntry()
                for ((sessionless, path) in listOf(
                    true to "sessionless.data/0.mctable",
                    false to "params.data/0.mctable"
                )) {
                    val table = t.getValue(sessionless)
                    z.putNextEntry(ZipEntry(path))
                    z.write(
                        McTable().container(
                            McTable().build(
                                schemaHash,
                                counts,
                                table.bools,
                                table.ints,
                                table.doubles,
                                table.strings
                            )
                        )
                    )
                    z.closeEntry()
                }
            }
        }.toByteArray()
        return name to zip
    }

    private fun parseValues(json: String): Map<String, McValue> {
        val out = HashMap<String, McValue>()
        // Each entry is named after its param.
        for (e in VisorJson.decodeFromString<List<JsonObject>>(json)) {
            if ((e["value_source"] as? JsonPrimitive)?.let { LooseInt.read(it.content) } != 0) continue
            for ((k, v) in e) if (k != "value_source" && v !is JsonNull) out[k] = value(v)
        }
        return out
    }

    /** A whole number as a Long, any other as a Double: 1.0 is no Long, so that a double param stays one. */
    private fun value(v: JsonElement): McValue = when {
        v !is JsonPrimitive -> McValue.Raw(v)
        v.isString -> McValue.Text(v.content)
        else -> v.booleanOrNull?.let(McValue::Bool) ?: v.content.toLongOrNull()?.let(McValue::Int64)
        ?: v.content.toDoubleOrNull()?.let(McValue::Real) ?: McValue.Text(v.content)
    }

    private fun valuesJson(values: Map<String, McValue>): String =
        VisorJson.encodeToString(values.map { (k, v) ->
            mapOf(
                k to element(v),
                "value_source" to JsonPrimitive(0)
            )
        })

    private fun element(v: McValue): JsonElement = when (v) {
        is McValue.Raw -> v.json
        is McValue.Bool -> JsonPrimitive(v.value)
        is McValue.Real -> VisorJson.encodeToJsonElement(PlainDouble, v.value)
        is McValue.Int64 -> JsonPrimitive(v.value)
        is McValue.Text -> JsonPrimitive(v.value)
    }

    /** One table's values by slot, a map for each type. */
    private class Slots {
        val bools = HashMap<Int, Boolean>()
        val ints = HashMap<Int, Long>()
        val doubles = HashMap<Int, Double>()
        val strings = HashMap<Int, String>()

        fun isEmpty() = bools.isEmpty() && ints.isEmpty() && doubles.isEmpty() && strings.isEmpty()
    }

    @Serializable
    private class SessionInfo(@SerialName("session_id") @Serializable(LooseString::class) val sessionId: String = "")

    private companion object {
        const val NAMESPACE = "mobileconfig"
        const val VALUES = "values.json"
        const val BASELINE = "baseline.json"
        const val MAP = "params_map.bin"
        const val GLASSES_MAP = "glasses_params_map.bin"
        const val NAMES = "params_names.json"
        const val SESSION = "session_info.json"
        const val REPORTED = "reported.json"
        const val TIMESTAMP = "current_timestamp.txt"
        const val LAST_STAMP = "last_stamp.txt"
        const val NO_PAIR = "none"
        const val BUG_REPORTER = 7006
        const val NOT_SERVED = 0xC001
        const val STAMP = "MMM-dd-yyyy-HH-mm-ss"
        const val STALE_MARGIN_MS = 15 * 60_000L
        const val READ_TIMEOUT_MS = 10 * 60_000L

        // A full report took 8 to 9 minutes over Bluetooth on one AirShield 16 pair (#180).
        const val FULL_READ_TIMEOUT_MS = 20 * 60_000L

        // Auto-import looks every 15 s, so an import on its way starts well inside this.
        const val BRING_OVER_MS = 2 * 60_000L

        // BugReportParams.mode 1: the lite report, without dumpstate.
        const val LITE_REPORT = 1
        const val FULL_REPORTS_ONLY = 16
        const val SEND_TIMEOUT_MS = 60_000L

        // One sessionless, one sessioned.
        val FILLERS = mapOf(
            "smartglasses_test_config.test_1" to true,
            "smartglasses_test_config_sessioned.gw_test_1" to false
        )
    }
}

/** MobileConfig values as the mctable the glasses read: each kind's values by slot, and a meta for each that says whether there is one. */
internal class McTable @Inject constructor() {
    companion object {
        private const val NULL_META = 1
        private const val MAGIC = 123456
        private const val TRUE: Byte = -128
    }

    fun container(body: ByteArray): ByteArray =
        byteArrayOf(0x3c, 0xf1.toByte(), 1, 8) +
                ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size + 10)
                    .array() + body + byteArrayOf(0x3c, 0xf1.toByte())

    fun build(
        hash: String,
        counts: IntArray,
        bools: Map<Int, Boolean>,
        ints: Map<Int, Long>,
        doubles: Map<Int, Double>,
        strings: Map<Int, String>
    ): ByteArray {
        val (nb, ni, nd, ns) = counts.toList()
        val b = FlatBufferBuilder(1 shl 16)
        // The zeros too: the glasses' readers get every field.
        b.forceDefaults(true)
        fun metas(count: Int, values: Map<Int, *>) =
            IntArray(count) { if (it in values) 0 else NULL_META }

        val none = IntArray(0)
        val empty = b.createString("")

        val schemaHash = b.createString(hash)
        val boolValues = MobileConfigTable.createBoolValuesVector(
            b,
            ByteArray(nb) { if (bools[it] == true) TRUE else 0 })
        val boolMetas = MobileConfigTable.createBoolMetasVector(b, metas(nb, bools))
        val intValues = MobileConfigTable.createIntValuesVector(
            b,
            LongArray(ni) { ints[it] ?: 0 })
        val intMetas = MobileConfigTable.createIntMetasVector(b, metas(ni, ints))
        val doubleValues = MobileConfigTable.createDoubleValuesVector(
            b,
            DoubleArray(nd) { doubles[it] ?: 0.0 })
        val doubleMetas = MobileConfigTable.createDoubleMetasVector(b, metas(nd, doubles))
        val texts = IntArray(ns) { strings[it]?.let(b::createString) ?: empty }
        val stringValues = MobileConfigTable.createStringValuesVector(b, texts)
        val stringMetas = MobileConfigTable.createStringMetasVector(b, metas(ns, strings))
        // An empty vector is the same bytes whatever it would hold.
        val nothing = MobileConfigTable.createUnknown5Vector(b, none)

        MobileConfigTable.startMobileConfigTable(b)
        MobileConfigTable.addSchemaHash(b, schemaHash)
        MobileConfigTable.addBoolValues(b, boolValues)
        MobileConfigTable.addBoolMetas(b, boolMetas)
        MobileConfigTable.addIntValues(b, intValues)
        MobileConfigTable.addIntMetas(b, intMetas)
        MobileConfigTable.addUnknown5(b, nothing)
        MobileConfigTable.addUnknown6(b, nothing)
        MobileConfigTable.addDoubleValues(b, doubleValues)
        MobileConfigTable.addDoubleMetas(b, doubleMetas)
        MobileConfigTable.addStringValues(b, stringValues)
        MobileConfigTable.addStringMetas(b, stringMetas)
        MobileConfigTable.addUnknown11(b, nothing)
        MobileConfigTable.addTableMagic(b, MAGIC)
        MobileConfigTable.addUnknown14(b, nothing)
        MobileConfigTable.addMagic(b, MAGIC)
        MobileConfigTable.addUnknown16(b, 0)
        MobileConfigTable.addUnknown17(b, nothing)
        MobileConfigTable.addUnknown18(b, nothing)
        MobileConfigTable.addUnknown19(b, nothing)
        MobileConfigTable.addUnknown20(b, empty)
        MobileConfigTable.addUnknown21(b, empty)
        MobileConfigTable.addUnknown22(b, 0)
        MobileConfigTable.addUnknown23(b, nothing)
        MobileConfigTable.addUnknown24(b, nothing)
        MobileConfigTable.addUnknown25(b, nothing)
        MobileConfigTable.addUnknown26(b, nothing)
        MobileConfigTable.addUnknown27(b, 0)
        MobileConfigTable.addUnknown28(b, empty)
        MobileConfigTable.finishMobileConfigTableBuffer(
            b,
            MobileConfigTable.endMobileConfigTable(b)
        )
        return b.sizedByteArray()
    }
}
