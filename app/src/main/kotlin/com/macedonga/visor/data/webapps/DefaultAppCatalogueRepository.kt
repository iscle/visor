package com.macedonga.visor.data.webapps

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.nonBlank
import com.macedonga.visor.data.identity.obj
import com.macedonga.visor.data.identity.path
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.repository.apps.AppCatalogueRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val CATALOGUE_DOC = "162073133810897320918043833139"

class DefaultAppCatalogueRepository @Inject constructor(private val login: DefaultLoginRepository, private val graph: MetaGraph, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) : AppCatalogueRepository {
    override suspend fun fetch(serial: String, release: String): List<CatalogueApp> =
        withContext(ioDispatcher) { query(login.source.get(), serial, release) }

    /**
     * WearablesAppStoreCatalogQuery, the store's list for [serial] running [osVersion], the glasses' wearables release
     * version. Only web apps come back: an app with a web address; the others name a package and are not listed here.
     */
    private suspend fun query(token: Token, serial: String, osVersion: String): List<CatalogueApp> {
        val variables = buildJsonObject {
            put("osVersion", osVersion)
            put("serial", serial)
        }
        val (_, json) = graph.query(token, "WearablesAppStoreCatalogQuery", CATALOGUE_DOC, variables)
        val edges = json.path("data", "viewer", "user", "discovery_applications")?.get("edges") as? JsonArray
            ?: return emptyList()
        return edges.mapNotNull { edge ->
            val node = (edge as? JsonObject)?.obj("node") ?: return@mapNotNull null
            CatalogueApp(
                name = node.text("display_name") ?: return@mapNotNull null,
                url = node.nonBlank("web_app_url") ?: return@mapNotNull null,
                manifest = node.nonBlank("signed_web_app_manifest"),
            )
        }
    }
}
