package com.macedonga.visor.data.assistant.mcp

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.repository.assistant.McpServerRepository
import com.macedonga.visor.domain.util.LooseList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/** The servers, in this app's private storage with their tokens. */
@Singleton
class DefaultMcpServerRepository @Inject constructor(stores: Stores) : McpServerRepository {
    private val saved = stores.part(Shelf.SECRETS, "mcp", emptyList(), LooseList(McpServer.serializer()))
    override val servers: StateFlow<List<McpServer>> get() = saved.state

    override fun get(id: String): McpServer? = saved.value.firstOrNull { it.id == id }

    override fun add(server: McpServer) = saved.update { all -> all.filter { it.id != server.id } + server }

    /** Changes [id] in place; a server removed meanwhile stays removed. */
    override fun update(id: String, change: (McpServer) -> McpServer) = saved.update { all -> all.map { if (it.id == id) change(it) else it } }

    override fun remove(id: String) = saved.update { all -> all.filter { it.id != id } }
}
