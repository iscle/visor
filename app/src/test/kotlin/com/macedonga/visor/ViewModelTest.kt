package com.macedonga.visor

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.RestoreState
import com.macedonga.visor.domain.model.backup.RestoredBackup
import com.macedonga.visor.domain.model.backup.WrongPassphraseException
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.RingPhase
import com.macedonga.visor.domain.model.setup.ProvisionStatus
import com.macedonga.visor.presentation.findmy.FindMyViewModel
import com.macedonga.visor.presentation.home.HomeViewModel
import com.macedonga.visor.presentation.home.ImportShown
import com.macedonga.visor.presentation.onboarding.OnboardingViewModel
import com.macedonga.visor.presentation.onboarding.Page
import com.macedonga.visor.presentation.settings.AccountRow
import com.macedonga.visor.presentation.settings.AccountsViewModel
import com.macedonga.visor.presentation.settings.AddFailure
import com.macedonga.visor.presentation.settings.BackupViewModel
import com.macedonga.visor.presentation.settings.GlassesPageViewModel
import com.macedonga.visor.presentation.settings.RowState
import com.macedonga.visor.presentation.settings.SettingsViewModel
import com.macedonga.visor.presentation.settings.WifiList
import com.macedonga.visor.presentation.settings.WifiNetworksViewModel
import com.macedonga.visor.presentation.settings.WifiResult
import com.macedonga.visor.presentation.settings.WifiSheet
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ViewModelTest {
    @Before fun keys() = FakeKeystore.install()
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val reach by lazy { EntryPointAccessors.fromApplication(app, AppReach::class.java) }

    private inline fun <reified M : ViewModel> with(crossinline test: (M) -> Unit) {
        ActivityScenario.launch(TestHost::class.java).use { s -> s.onActivity { test(ViewModelProvider(it)[M::class.java].also(::watched)) } }
    }

    // A screen collects its model's states; shared while watched, they are only kept up then.
    private fun watched(m: ViewModel) {
        for (get in m.javaClass.methods) {
            if (get.parameterCount != 0 || !StateFlow::class.java.isAssignableFrom(get.returnType)) continue
            val flow = get.invoke(m) as StateFlow<*>
            m.viewModelScope.launch { flow.collect {} }
        }
    }
    @Test fun `setup walks back to where it came from`() {
        ActivityScenario.launch(TestHost::class.java).onActivity { a ->
            val m = ViewModelProvider(a)[OnboardingViewModel::class.java]
            m.begin("first", welcome = true, changeOwner = false)
            assertEquals(Page.WELCOME, m.state.value.walk.page)
            m.next(); assertEquals(Page.ACCESS, m.state.value.walk.page)
            assertTrue(m.back()); assertEquals(Page.WELCOME, m.state.value.walk.page); assertFalse(m.back())
            m.next()
            m.begin("first", welcome = true, changeOwner = false); assertEquals("back from the login page", Page.ACCESS, m.state.value.walk.page)
            m.begin("second", welcome = false, changeOwner = true); assertEquals("opened again", Page.LOGIN, m.state.value.walk.page)
            assertFalse(m.back())
        }
    }

    @Test fun `glasses without the find-my sound are asked nothing, and the page says so`() = with<FindMyViewModel> { m ->
        assertFalse(m.state.value.soundable)
        m.ring()
        // Straight away, with no lease sent: before, the phone asked and waited for an answer that never came.
        assertEquals(RingPhase.UNSUPPORTED, reach.theFindMyRepository().ring.value)
        assertEquals(RingPhase.UNSUPPORTED, m.state.value.ring)
    }

    @Test fun `home without a pair`() {
        ActivityScenario.launch(TestHost::class.java).onActivity { a ->
            val s = ViewModelProvider(a)[HomeViewModel::class.java].state.value
            assertEquals(null, s.currentPair); assertTrue(s.shots.isEmpty())
            ViewModelProvider(a)[SettingsViewModel::class.java]
        }
    }

    @Test fun `each visit to the setup starts afresh, and coming back within one goes on`() = with<OnboardingViewModel> { m ->
        m.begin("one", welcome = true, changeOwner = false)
        m.go(Page.LOGIN)
        // Back from Meta's login page.
        m.begin("one", welcome = true, changeOwner = false)
        assertEquals(Page.LOGIN, m.state.value.walk.page)
        m.begin("two", welcome = true, changeOwner = false)
        assertEquals(Page.WELCOME, m.state.value.walk.page)
        assertFalse(m.back())
    }

    @Test fun `setup asks for the login and the pair before linking`() = with<OnboardingViewModel> { m ->
        // Without Bluetooth's permission the access page comes first, also later on.
        m.begin("one", welcome = false, changeOwner = false)
        assertEquals(Page.ACCESS, m.state.value.walk.page)
        m.next(); assertEquals(Page.LOGIN, m.state.value.walk.page)
        m.next(); assertEquals(Page.PAIRING, m.state.value.walk.page)
        m.next(); assertEquals(Page.LINKING, m.state.value.walk.page)
        m.openLogin()
        m.begin("two", welcome = false, changeOwner = false)
        assertFalse(m.state.value.walk.loginOpened)
        assertFalse(m.back())
        assertEquals(ProvisionStatus.Idle, m.state.value.status)
    }

    private fun pair(serial: String) = IdentityBundle(ByteArray(8) { 7 }, "AA:BB:CC:00:00:01", serial, "2026-01-01T00:00:00Z", "change-owner", BundleState.VERIFIED.value)

    @Test fun `the glasses page lists the pairs, renames and forgets them`() {
        runBlocking { reach.theIdentityStore().run { save(pair("SER1")); save(pair("SER2")) } }
        with<GlassesPageViewModel> { m ->
            assertEquals(emptyList<IdentityBundle>(), m.state.value.bundles)
            m.refresh()
            until("the pairs") { m.state.value.bundles.size == 2 }
            val s = m.state.value
            assertEquals(setOf("SER1", "SER2"), s.bundles.map { it.serial }.toSet())
            assertEquals(LoginStatus.LoggedOut, s.loginStatus)
            assertEquals(listOf(null, false, false), listOf(s.look, s.running, s.overLe))
            m.rename("SER1", "Blue ones")
            until("the name") { m.state.value.seen["SER1"]?.name == "Blue ones" }
            assertTrue(m.state.value.seen.getValue("SER1").nameToSend)
            var done = false
            m.forget("SER1") { done = true }
            until("the pair gone") { done && m.state.value.run { bundles.size == 1 && "SER1" !in seen } }
            assertEquals(listOf("SER2"), m.state.value.bundles.map { it.serial })
        }
        assertEquals(listOf("SER2"), runBlocking { reach.theIdentityStore().all() }.map { it.serial })
    }

    @Test fun `a backup is saved, read back and restored`() = with<BackupViewModel> { m ->
        assertEquals(listOf(null, RestoreState.Idle), m.state.value.run { listOf(last, restore) })
        val uri = Uri.fromFile(File(app.cacheDir, "visor.json")).toString()
        reach.theAssistantConfigStore().update { it.copy(instructions = "short") }
        val read = run { var file: BackupFile? = null; wait { m.save(uri); file = m.read(uri) }; file as BackupFile.Plain }
        until("its date") { m.state.value.last != null }
        reach.theAssistantConfigStore().update { it.copy(instructions = "long") }
        m.startRestore(read.data)
        until("the restore") { m.state.value.restore !is RestoreState.Running }
        assertEquals(RestoreState.Done(RestoredBackup(notWritten = 0, voiceChecked = true)), m.state.value.restore)
        assertEquals("short", reach.theAssistantConfigStore().config.value.instructions)
    }

    @Test fun `an encrypted backup opens with its passphrase only`() = with<BackupViewModel> { m ->
        val uri = Uri.fromFile(File(app.cacheDir, "visor-locked.json")).toString()
        wait {
            val passphrase = "made up words".toCharArray()
            m.saveEncrypted(uri, passphrase)
            assertTrue("the passphrase is wiped", passphrase.none { it.isLetter() })
            val file = m.read(uri) as BackupFile.Encrypted
            assertNotNull(file.savedAt)
            assertTrue(m.decrypt(file.envelope, "made up words".toCharArray()).containsKey("credentials"))
            assertTrue(runCatching { m.decrypt(file.envelope, "other words".toCharArray()) }.exceptionOrNull() is WrongPassphraseException)
        }
    }

    @Test fun `a restore that fails says so and can be tried again`() = with<BackupViewModel> { m ->
        m.startRestore(Json.parseToJsonElement("""{"assistant":{"glassesVoice":"loud"}}""").jsonObject)
        until("the failure") { m.state.value.restore is RestoreState.Failed }
        m.startRestore(JsonObject(emptyMap()))
        // Running at once, so the page does not show the old outcome meanwhile.
        assertTrue(m.state.value.restore !is RestoreState.Failed)
        until("the second") { m.state.value.restore is RestoreState.Done }
    }

    /** Runs [work] from the main thread, with its own work still done. */
    private fun wait(work: suspend () -> Unit) {
        val job = CoroutineScope(Dispatchers.Main).async { work() }
        until("the work") { job.isCompleted }
        job.getCompletionExceptionOrNull()?.let { throw it }
    }

    @Test fun `without glasses the Wi-Fi networks stay unknown and nothing is saved`() = with<WifiNetworksViewModel> { m ->
        assertEquals(listOf(WifiList.Unread, false, null), m.state.value.run { listOf(list, busy, result) })
        m.refresh()
        until("the list") { m.state.value.list == WifiList.Failed }
        until("the end") { !m.state.value.busy }
        m.startAdding()
        m.save("Home", "made-up-pass")
        until("the save") { m.state.value.sheet != WifiSheet.Open() && !m.state.value.busy }
        // Said to the sheet that asked, which stays open, not on the page.
        assertEquals(listOf(WifiSheet.Open(AddFailure.FAILED), null), m.state.value.run { listOf(sheet, result) })
        m.clearAddFailure()
        until("the failure cleared") { m.state.value.sheet == WifiSheet.Open() }
        m.stopAdding()
        until("the sheet closed") { m.state.value.sheet == WifiSheet.Closed }
        m.remove("Home")
        until("the removal") { m.state.value.result == WifiResult.FAILED && !m.state.value.busy }
        m.clearResult()
        assertEquals(null, m.state.value.result)
    }

    @Test fun `logged out, each account row says so on its own`() = with<AccountsViewModel> { m ->
        assertEquals(RowState.Idle, m.state.value.row(AccountRow.META))
        m.linkMeta()
        until("the Meta row") { m.state.value.row(AccountRow.META) == RowState.Done(LinkOutcome.LOGGED_OUT) }
        assertFalse(m.state.value.busy)
        m.linkProvider(AccountRow.INSTAGRAM)
        until("the Instagram row") { m.state.value.row(AccountRow.INSTAGRAM) == RowState.Done(LinkOutcome.LOGGED_OUT) }
        assertEquals(RowState.Idle, m.state.value.row(AccountRow.FACEBOOK))
        assertEquals(null, m.state.value.meta)
    }

    @Test fun `home says there is no pair once it has looked, and shows one that is set up`() = with<HomeViewModel> { m ->
        assertEquals(null, m.state.value.paired)
        m.refresh()
        until("the store read") { m.state.value.paired == false }
        val s = m.state.value
        assertEquals(listOf(false, false, null, null, false), s.run { listOf(running, live, problem, peeking, starDue) })
        assertEquals(0, s.pairs.size + s.captures.size + s.seen.size + s.bands.size)
        assertEquals(ImportShown.Idle, s.importShown)
        runBlocking { reach.theIdentityStore().save(pair("SER1")) }
        m.refresh()
        // Two flows, joined: one can arrive before the other.
        until("the pair") { m.state.value.paired == true && m.state.value.pairs.isNotEmpty() }
        assertEquals(listOf("SER1" to "AA:BB:CC:00:00:01"), m.state.value.pairs.map { it.serial to it.address })
    }
}
