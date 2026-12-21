package com.macedonga.visor.data.webapps

import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.apps.WebAppToolRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Web apps' WebMCP tools for the wearer's assistant. Two MobileConfig flags: web_on_hn.webapp_webmcp gives pages
 * `document.modelContext`, and wearables_agentic_nova.forward_webmcp_requests_to_server sends a turn with a web app's
 * tools to the phone, where Visor offers them to the model (ev57 field 54) and calls them (ev311).
 */
@Singleton
class DefaultWebAppToolRepository @Inject constructor(
    private val config: DefaultGlassesConfigRepository,
    private val log: DefaultEventLogRepository,
) : WebAppToolRepository {
    override val on: Flow<Boolean?> = config.state.map { s ->
        if (s.params.isEmpty()) null else FLAGS.all { s.isOn(it) }
    }.distinctUntilChanged()

    override suspend fun set(on: Boolean): ConfigWrite {
        if (!config.readOnce(READ_MS) {}) return ConfigWrite.Failed("the glasses' configuration could not be read")
        if (FLAGS.any { it !in config.state.value.params }) return ConfigWrite.Failed("these glasses' software has no web app tools")
        val why = config.send(FLAGS.associateWith { McValue.Bool(on) })
        if (why != null) return ConfigWrite.Failed(why)
        log.add("Web apps: tools for the assistant ${if (on) "on" else "off"}")
        return ConfigWrite.Sent
    }

    companion object {
        val FLAGS = listOf(
            "web_on_hn.webapp_webmcp",
            "wearables_agentic_nova.forward_webmcp_requests_to_server"
        )
        private const val READ_MS = 5 * 60_000L
    }
}
