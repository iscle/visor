@file:OptIn(KitInternal::class)

package com.macedonga.visor.data.kit

import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.KitServer
import com.macedonga.visor.kit.server.McpAdapter
import com.macedonga.visor.kit.server.ShellServer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Visor's side of the VDK: apps bind [KitService] for [server], and what they may do is only what the person granted
 * them. While Developer mode is on, the `visor` command on a computer also reaches the VDK, through adb and
 * [ShellServer].
 */
@Singleton
class KitHost @Inject constructor(
    private val developer: DefaultDeveloperRepository,
    private val grants: DefaultKitGrantRepository,
    routes: KitRoutes,
    private val clients: DefaultNetworkClientRepository,
    private val network: DefaultKitNetworkRepository,
    private val webhooks: KitWebhooks,
    private val webApps: DefaultWebAppGrantRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val scope = scopes.default("KitHost")

    private val gate = object : Gate {
        override fun admit(uid: Int): Caller? {
            val app = grants.packageOf(uid) ?: return null
            return Caller(uid, app)
        }

        override fun granted(caller: Caller): Set<Scope> = when {
            caller.uid == DefaultWebAppGrantRepository.WEB_UID -> webApps.scopesOf(caller.packageName)
            caller.network -> clients.scopesOf(caller.packageName)
            else -> grants.scopesOf(caller.packageName)
        }

        override fun grants(): Map<String, Set<Scope>> =
            grants.all.value.keys.associateWith(grants::scopesOf)

        override fun setGranted(packageName: String, scopes: Set<Scope>): Boolean =
            grants.set(packageName, scopes)

        override fun greeted(caller: Caller, hello: Hello) {
            log.add("VDK: ${caller.packageName} connected with VDK ${hello.kit}, protocol ${hello.protocol}")
        }

        override fun left(caller: Caller) {
            if (!caller.network) grants.forgetOnce(caller.packageName)
        }
    }

    private val dispatcher = Dispatcher(BuildConfig.VERSION_NAME, gate, routes.routes(), log::add)
    val server = KitServer(dispatcher)
    private val shell = ShellServer(dispatcher)
    private val mcp = McpAdapter(dispatcher, "Visor", BuildConfig.VERSION_NAME)

    /** For the app's start: follows Developer mode and the grants for as long as the process lives. */
    fun start() {
        webhooks.start(dispatcher)
        webApps.start(dispatcher)
        scope.launch {
            developer.on.collect { on -> if (on) openShell() else shell.stop() }
        }
        scope.launch {
            // Streams of a scope the person took back end now.
            combine(
                grants.all,
                clients.all,
                webApps.grants
            ) { _, _, _ -> }.collect { dispatcher.recheck() }
        }
        scope.launch(ioDispatcher) {
            combine(clients.on, clients.lan) { on, lan -> on to lan }.collect { (on, lan) ->
                if (on) openNetwork(lan) else network.stop()
            }
        }
    }

    private fun openNetwork(lan: Boolean) {
        try {
            network.start(dispatcher, mcp, lan)
        } catch (e: Exception) {
            // Ktor reports a taken port in its own exception types.
            log.add("Kit: the network door did not open: $e")
        }
    }

    private fun openShell() {
        try {
            shell.start()
        } catch (e: IOException) {
            log.add("VDK: the adb socket is taken by another process: ${e.message}")
        }
    }
}
