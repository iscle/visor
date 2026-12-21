package com.macedonga.visor.data.kit

import android.content.Context
import android.content.pm.PackageManager
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.domain.repository.apps.KitGrantRepository
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.kit.protocol.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer

/**
 * The scopes each app holds through the VDK, by package. A grant belongs to the signing certificate the app had when
 * the person granted it: another app installed later under the same package holds nothing.
 */
@Singleton
class DefaultKitGrantRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    stores: Stores
) : KitGrantRepository {
    // An entry that does not read grants nothing, and leaves the others.
    private val saved = stores.part(
        Shelf.SETTINGS,
        "kit_grants",
        emptyMap(),
        LooseMap(String.serializer(), Stored.serializer())
    )
    override val all: StateFlow<Map<String, KitGrant>> =
        saved.field { apps ->
            apps.mapValues { (_, g) ->
                KitGrant(
                    g.certificate,
                    g.scopes.mapTo(LinkedHashSet(), ::Scope)
                )
            }
        }

    // Scopes allowed only this time, by package: they end with the app's last connection, or with Visor.
    private val once = ConcurrentHashMap<String, Set<Scope>>()

    /** The scopes [app] holds now; none when its certificate changed since the grant. */
    fun scopesOf(app: String): Set<Scope> {
        val grant = all.value[app]
        val kept =
            if (grant != null && certificateOf(app) == grant.certificate) grant.scopes else emptySet()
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
    override fun set(app: String, scopes: Set<Scope>): Boolean {
        if (scopes.isEmpty()) {
            saved.update { it - app }
        } else {
            val certificate = certificateOf(app) ?: return false
            saved.update { apps -> apps + (app to Stored(certificate, scopes.map { it.id })) }
        }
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
        val signing = context.packageManager.getPackageInfo(
            app,
            PackageManager.GET_SIGNING_CERTIFICATES
        ).signingInfo ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        signing.apkContentsSigners.map { cert ->
            digest.digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }.sorted().joinToString(",")
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /** One app's grant, with its scopes by their ids. */
    @Serializable
    private class Stored(val certificate: String, val scopes: List<String>)
}
