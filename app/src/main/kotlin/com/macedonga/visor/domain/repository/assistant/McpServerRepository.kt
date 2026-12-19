package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.McpServer
import kotlinx.coroutines.flow.StateFlow

/** The MCP servers the person added. */
interface McpServerRepository {
    val servers: StateFlow<List<McpServer>>
    fun get(id: String): McpServer?
    fun add(server: McpServer)

    /** Changes [id] in place; a server removed meanwhile stays removed. */
    fun update(id: String, change: (McpServer) -> McpServer)
    fun remove(id: String)
}
