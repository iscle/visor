package com.macedonga.visor.data.reminders

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.domain.model.assistant.Reminder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Where the reminders' copy goes. Each answers false when it was not taken, and throws when it could not ask. */
interface ReminderServer {
    /** There is a Meta login to ask with. */
    fun signedIn(): Boolean
    suspend fun create(r: Reminder): Boolean
    suspend fun update(r: Reminder): Boolean
    suspend fun delete(ids: List<String>): Boolean
}

/**
 * Meta's copy of the reminders, through the Meta app's own mutations. The answer only says whether it was taken; the
 * reminders come back to Meta's app through RLDrive's server sync, which Visor does not run.
 */
@Singleton
class MetaReminders @Inject constructor(private val login: DefaultLoginRepository, private val graph: MetaGraph) : ReminderServer {

    override fun signedIn(): Boolean = login.source.cachedToken() != null

    override suspend fun create(r: Reminder): Boolean = post("ARCreateReminder", CREATE_DOC, createVariables(r))?.get("xar_create_reminder")
        ?.let { it as? JsonObject }?.get("creation_timestamp_ms").let { it is JsonPrimitive && it !is JsonNull }

    override suspend fun update(r: Reminder): Boolean = post("ARUpdateReminder", UPDATE_DOC, updateVariables(r)) != null

    override suspend fun delete(ids: List<String>): Boolean = post("ARDeleteReminder", DELETE_DOC, deleteVariables(ids)) != null

    private suspend fun post(name: String, doc: String, variables: JsonObject): JsonObject? {
        val (status, json) = login.source.withToken { graph.query(it, name, doc, variables) }
        if (status !in 200..299 || json["errors"] != null) return null
        return json["data"]?.jsonObject
    }

    internal companion object {
        const val CREATE_DOC = "5286166212883813428459467195"
        const val UPDATE_DOC = "7154521565458376605604144127"
        const val DELETE_DOC = "841767457071358609686205330"

        // As the Meta app sends them: times are strings of milliseconds, and what is null is left out.
        fun createVariables(r: Reminder) = buildJsonObject {
            put("title", r.title)
            put("trigger_type", if (r.at == null) "UNSCHEDULED" else "DATE")
            r.at?.let { put("trigger_timestamp_ms", it.toString()) }
            put("reminder_id", r.id)
        }

        fun updateVariables(r: Reminder) = buildJsonObject {
            put("reminder_id", r.id)
            r.at?.let { put("datetime", it.toString()) }
            put("title", r.title)
            put("trigger_type", if (r.at == null) "UNSCHEDULED" else "DATE")
        }

        fun deleteVariables(ids: List<String>) = buildJsonObject { put("reminder_ids", JsonArray(ids.map(::JsonPrimitive))) }
    }
}
