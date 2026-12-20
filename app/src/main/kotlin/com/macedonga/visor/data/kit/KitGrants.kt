package com.macedonga.visor.data.kit

import android.content.Context
import android.content.pm.PackageManager
import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.domain.repository.apps.KitGrantRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.kit.protocol.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * The scopes each app holds through the VDK, by package. A grant belongs to the signing certificate the app had when
 * the person granted it: another app installed later under the same package holds nothing.
 */
@Singleton
class KitGrants @Inject constructor(@ApplicationContext private val context: Context) : KitGrantRepository {
    private val prefs = context.getSharedPreferences("kit_grants", Context.MODE_PRIVATE)
    private val _all = MutableStateFlow(read())
    override val all: StateFlow<Map<String, KitGrant>> = _all.asStateFlow()

    // Scopes allowed only this time, by package: they end with the app's last connection, or with Visor.
    private val once = ConcurrentHashMap<String, Set<Scope>>()

    /** The scopes [app] holds now; none when its certificate changed since the grant. */
    fun scopesOf(app: String): Set<Scope> {
        val grant = _all.value[app]
        val kept = if (grant != null && certificateOf(app) == grant.certificate) grant.scopes else emptySet()
        return kept + once[app].orEmpty()
    }

    /** Lets [app] use [scopes] until it closes its last connection to Visor. */
    fun allowOnce(app: String, scopes: Set<Scope>) {
        once.merge(app, scopes) { a, b -> a + b }
    }

    /** Ends what [app] was allowed only this time. */
    fun forgetOnce(app: String) {
        once.remove(app)
    }

    /** Sets the scopes of [app]. False when it gets scopes but Visor cannot see it; taking all of them always works. */
    @Synchronized
    override fun set(app: String, scopes: Set<Scope>): Boolean {
        if (scopes.isEmpty()) {
            _all.value -= app
        } else {
            val certificate = certificateOf(app) ?: return false
            _all.value += app to KitGrant(certificate, scopes)
        }
        write()
        return true
    }

    /** The package behind [uid]; the first one for a shared uid. */
    fun packageOf(uid: Int): String? = context.packageManager.getPackagesForUid(uid)?.minOrNull()

    override fun labelOf(app: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() }
    } catch (e: PackageManager.NameNotFoundException) {
        app
    }

    /** SHA-256 of the certificates that sign [app] now, or null when Visor cannot see the app. */
    fun certificateOf(app: String): String? = try {
        val signing = context.packageManager.getPackageInfo(app, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        signing.apkContentsSigners.map { cert -> digest.digest(cert.toByteArray()).joinToString("") { "%02x".format(it) } }.sorted().joinToString(",")
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun read(): Map<String, KitGrant> {
        val text = prefs.getString(KEY, null) ?: return emptyMap()
        val apps = runCatching { VisorJson.decodeFromString<JsonObject>(text) }.getOrNull() ?: return emptyMap()
        // An entry that does not read grants nothing, and leaves the others.
        return buildMap {
            for ((app, json) in apps) {
                val grant = runCatching { VisorJson.decodeFromJsonElement<Stored>(json) }.getOrNull() ?: continue
                if (grant.certificate.isEmpty()) continue
                put(app, KitGrant(grant.certificate, grant.scopes.filter { it.isNotEmpty() }.mapTo(LinkedHashSet(), ::Scope)))
            }
        }
    }

    private fun write() {
        val apps = _all.value.mapValues { (_, grant) -> Stored(grant.certificate, grant.scopes.map { it.id }) }
        prefs.edit().putString(KEY, VisorJson.encodeToString(apps)).apply()
    }

    /** One app's grant, kept by its package. */
    @Serializable
    private class Stored(
        @Serializable(LooseString::class) val certificate: String,
        @Serializable(LooseList::class) val scopes: List<@Serializable(LooseString::class) String>,
    )

    private companion object {
        const val KEY = "apps"
    }
}
