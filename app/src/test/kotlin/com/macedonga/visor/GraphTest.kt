package com.macedonga.visor

import android.content.ComponentName
import android.content.IntentFilter
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GraphTest {
    @Before fun keys() = FakeKeystore.install()
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }

    @Test fun `the app starts with its whole graph, and its components exist`() {
        assertNotNull(app.logFeed)
        val p = app.packageManager.getPackageInfo(app.packageName, 4 or 2 or 1 or 8)
        val names = (p.services.orEmpty().toList() + p.receivers.orEmpty() + p.activities.orEmpty()).map { it.name }.filter { it.startsWith("com.macedonga") }
        names.forEach { Class.forName(it) }
    }

    /** One line per component of the main manifest: what Android and other apps reach it by. */
    @Test fun `the manifest's components keep their names, doors and filters`() {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.GET_META_DATA
        val info = app.packageManager.getPackageInfo(app.packageName, flags)
        val pm = shadowOf(app.packageManager)
        val lines = buildList {
            info.activities.orEmpty().filter(::ours).forEach { add(line("activity", it, it.permission, pm.getIntentFiltersForActivity(nameOf(it)))) }
            info.services.orEmpty().filter(::ours).forEach { add(line("service", it, it.permission, pm.getIntentFiltersForService(nameOf(it)))) }
            info.receivers.orEmpty().filter(::ours).forEach { add(line("receiver", it, it.permission, pm.getIntentFiltersForReceiver(nameOf(it)))) }
            info.providers.orEmpty().filter { it.authority == "com.macedonga.visor.files" }.forEach {
                add("provider ${it.name} ${doors(it, it.readPermission)} grants=${it.grantUriPermissions}")
            }
        }
        assertEquals(COMPONENTS.trimIndent(), lines.sorted().joinToString("\n"))
    }

    @Test fun `the service may run for a connected device and the microphone`() {
        val s = app.packageManager.getServiceInfo(ComponentName(app, "com.macedonga.visor.entry.GlassesService"), 0)
        assertEquals(0x10 or 0x80, s.foregroundServiceType)
    }

    @Test fun `the app keeps one of everything, also behind its interface`() {
        val reach = EntryPointAccessors.fromApplication(app, AppReach::class.java)
        // A set is built anew for each who asks; its members are checked on their own below.
        val getters = AppReach::class.java.methods.filter { it.parameterCount == 0 && it.returnType != Set::class.java }.associateBy { it.name }
        val failed = getters.mapNotNull { (name, get) ->
            val first = get.invoke(reach)
            val same = first === get.invoke(reach)
            val behind = getters[name + "Repository"]
            if (same && (behind == null || first === behind.invoke(reach))) null else name
        }
        assertEquals(emptyList<String>(), failed)
        // 72 classes with their interface, and the 18 of AppReach's last part: a getter lost is a check lost.
        assertEquals(72 * 2 + 18, getters.size)
        assertEquals(72, getters.keys.count { it + "Repository" in getters })
    }

    @Test fun `the service starts each session watcher once`() {
        val watchers = EntryPointAccessors.fromApplication(app, AppReach::class.java).theSessionWatchers()
        assertEquals(
            listOf(
                "AssistantConfigKeeper", "AutoImporter", "CameraKeeper", "CustomWakePhraseKeeper", "DefaultDeveloperRepository", "FocusOnWear",
                "InternetSwitch", "LandscapeKeeper", "MuseWakeWordKeeper", "Navigation", "PhoneContacts", "PhoneSharing", "PlaceNotes",
            ),
            watchers.map { it::class.java.simpleName }.sorted(),
        )
    }

    private fun ours(c: ComponentInfo) = c.name.startsWith("com.macedonga.visor.") && c.name != TestHost::class.java.name && !c.name.startsWith("com.macedonga.visor.debug.")

    private fun nameOf(c: ComponentInfo) = ComponentName(c.packageName, c.name)

    private fun doors(c: ComponentInfo, permission: String?) =
        (if (c.exported) "exported" else "closed") + (if (c.enabled) "" else " disabled") + (permission?.let { " permission=$it" } ?: "")

    private fun line(kind: String, c: ComponentInfo, permission: String?, filters: List<IntentFilter>) =
        "$kind ${c.name} ${doors(c, permission)}" + filters.joinToString("") { f ->
            " [" + (f.actionsIterator().asSequence().sorted() + f.categoriesIterator()?.asSequence().orEmpty() + f.schemesIterator()?.asSequence().orEmpty().map { "scheme:$it" })
                .joinToString(" ") + "]"
        }

    private companion object {
        const val COMPONENTS = """
            activity com.macedonga.visor.MainActivity exported [android.intent.action.MAIN android.intent.category.LAUNCHER] [android.service.quicksettings.action.QS_TILE_PREFERENCES]
            activity com.macedonga.visor.entry.DeveloperActivity exported disabled [com.macedonga.visor.action.IMPORT_MEDIA com.macedonga.visor.action.START_VIDEO com.macedonga.visor.action.STOP_VIDEO com.macedonga.visor.action.TAKE_PHOTO com.macedonga.visor.action.TOGGLE_VIDEO android.intent.category.DEFAULT]
            activity com.macedonga.visor.entry.KitConsentActivity exported [com.macedonga.visor.kit.action.REQUEST_SCOPES android.intent.category.DEFAULT]
            activity com.macedonga.visor.entry.OAuthRedirectActivity exported [android.intent.action.VIEW android.intent.category.DEFAULT android.intent.category.BROWSABLE scheme:com.macedonga.visor]
            activity com.macedonga.visor.entry.ToolkitActivity closed
            provider androidx.core.content.FileProvider closed grants=true
            receiver com.macedonga.visor.entry.AfterUpdate closed [android.intent.action.MY_PACKAGE_REPLACED]
            receiver com.macedonga.visor.entry.DeveloperReceiver exported disabled [com.macedonga.visor.action.IMPORT_MEDIA com.macedonga.visor.action.START_VIDEO com.macedonga.visor.action.STOP_VIDEO com.macedonga.visor.action.TAKE_PHOTO com.macedonga.visor.action.TOGGLE_VIDEO]
            receiver com.macedonga.visor.entry.GlassesWidget closed [android.appwidget.action.APPWIDGET_UPDATE]
            receiver com.macedonga.visor.entry.ReminderReceiver closed [android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED android.intent.action.BOOT_COMPLETED]
            service com.macedonga.visor.entry.FrameService exported disabled [com.macedonga.visor.action.LIVE_FRAMES]
            service com.macedonga.visor.entry.GlassesPresence closed permission=android.permission.BIND_COMPANION_DEVICE_SERVICE [android.companion.CompanionDeviceService]
            service com.macedonga.visor.entry.GlassesService closed
            service com.macedonga.visor.entry.GlassesTile exported permission=android.permission.BIND_QUICK_SETTINGS_TILE [android.service.quicksettings.action.QS_TILE]
            service com.macedonga.visor.entry.KitService exported [com.macedonga.visor.kit.action.BIND]
            service com.macedonga.visor.entry.MirrorListener exported permission=android.permission.BIND_NOTIFICATION_LISTENER_SERVICE [android.service.notification.NotificationListenerService]
        """
    }
}
