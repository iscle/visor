package com.macedonga.visor.domain.model.assistant

import org.json.JSONObject

/** A tool a server offers. */
data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    val schema: JSONObject,
    // It only reads: what it did is not worth showing under the answer.
    val readOnly: Boolean,
)

/** An icon a server declares for itself (MCP 2025-11-25). */
data class IconRef(val src: String, val mimeType: String, val sizes: String, val theme: String)

/** Who the server says it is, and how it was reached. */
data class ServerInfo(
    val name: String,
    val version: String,
    val protocol: String,
    val instructions: String,
    val transport: Transport,
    val icons: List<IconRef> = emptyList(),
    val website: String = "",
)

/** What a tool gave back, as text for the model. */
data class ToolResult(val text: String, val isError: Boolean)
