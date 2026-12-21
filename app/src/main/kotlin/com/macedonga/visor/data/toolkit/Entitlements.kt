package com.macedonga.visor.data.toolkit

import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.nonBlank
import com.macedonga.visor.data.identity.obj
import com.macedonga.visor.data.identity.path
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.data.identity.token.Token
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** A glasses app the account holds in Meta's store, with where to download it for the glasses it was asked for. */
data class Entitlement(
    val name: String,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    /** The binary's address, for the serial it was asked for, read with the account's token. */
    val downloadUrl: String,
    /** SHA-256 of the binary, hex. */
    val sha256: String,
)

private const val BINARY_DOC = "31207897482983152130374864073"
private const val GRANT_DOC = "281359618216026307092023647224"

/** The glasses apps the account holds in Meta's store, asked of Meta's graph. */
@Singleton
class Entitlements @Inject constructor(private val graph: MetaGraph) {
    /**
     * GrantAppEntitlementMutation: adds the store app [appId] to the account, as the Meta app does before it installs
     * one. The package the entitlement names, or null when Meta named none.
     */
    suspend fun grant(token: Token, appId: String): String? {
        val (_, json) = graph.query(token, "GrantAppEntitlementMutation", GRANT_DOC, buildJsonObject { put("app", appId) })
        return json.path("data", "xar_grant_app_entitlement", "entitlement")?.nonBlank("package_name")
    }

    /**
     * WearablesAppStoreEntitlementBinaryQuery: the glasses apps the account holds for [serial] running [osVersion], the
     * glasses' wearables release. Entries without a binary (some of Meta's own apps) are left out.
     */
    suspend fun list(token: Token, serial: String, osVersion: String): List<Entitlement> {
        val variables = buildJsonObject {
            put("osVersion", osVersion)
            put("serial", serial)
        }
        val (_, json) = graph.query(token, "WearablesAppStoreEntitlementBinaryQuery", BINARY_DOC, variables)
        val edges = json.path("data", "viewer", "user", "binary_entitlements")?.get("edges") as? JsonArray ?: return emptyList()
        return edges.mapNotNull { edge ->
            val node = (edge as? JsonObject)?.obj("node") ?: return@mapNotNull null
            val url = node.nonBlank("download_url") ?: return@mapNotNull null
            Entitlement(
                name = node.text("name").orEmpty(),
                packageName = node.nonBlank("package_name") ?: return@mapNotNull null,
                versionCode = node["version_code"]?.jsonPrimitive?.longOrNull ?: 0,
                versionName = node.text("version_name").orEmpty(),
                downloadUrl = url + (if ('?' in url) "&" else "?") + "device_serial=$serial",
                sha256 = node.text("expected_hash").orEmpty(),
            )
        }
    }
}
