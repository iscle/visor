package com.macedonga.visor.data.assistant.mcp

import android.content.Context
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.repository.assistant.McpServerRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The servers, in this app's private storage with their tokens. */
@Singleton
class McpStore @Inject constructor(@ApplicationContext context: Context) : McpServerRepository {
    private val prefs = context.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    private val _servers = MutableStateFlow(load())
    override val servers: StateFlow<List<McpServer>> = _servers.asStateFlow()

    override fun get(id: String): McpServer? = _servers.value.firstOrNull { it.id == id }

    @Synchronized
    override fun add(server: McpServer) = save(_servers.value.filter { it.id != server.id } + server)

    /** Changes [id] in place; a server removed meanwhile stays removed. */
    @Synchronized
    override fun update(id: String, change: (McpServer) -> McpServer) = save(_servers.value.map { if (it.id == id) change(it) else it })

    @Synchronized
    override fun remove(id: String) = save(_servers.value.filter { it.id != id })

    private fun save(list: List<McpServer>) {
        prefs.edit().putString(KEY, VisorJson.encodeToString(list)).apply()
        _servers.value = list
    }

    private fun load(): List<McpServer> = runCatching {
        VisorJson.decodeFromString(LooseList(McpServer.serializer()), prefs.getString(KEY, null) ?: "[]")
    }.getOrDefault(emptyList())

    private companion object {
        const val KEY = "servers"
    }
}
