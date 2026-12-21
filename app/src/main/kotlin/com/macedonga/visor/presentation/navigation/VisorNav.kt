package com.macedonga.visor.presentation.navigation

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.util.Consumer
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.presentation.common.associateCompanion
import com.macedonga.visor.presentation.common.openLink
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.components.LocalBack
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.MarkOverlay
import com.macedonga.visor.presentation.stage.SharedStage
import com.macedonga.visor.presentation.stage.rememberStageHolder
import com.macedonga.visor.presentation.theme.Visor

/**
 * The app's graph: the home, and every screen it opens, also from outside: a notification, a shortcut, the tile.
 * [launch] is the place the app was started at, null when it was not or when the activity comes back with its state.
 */
@Composable
fun VisorNav(markAtLaunch: Boolean, launch: Destination? = null, model: NavViewModel = hiltViewModel()) {
    // The launch place is in the first back stack, so the first frame is already it.
    val nav = rememberNavigator { launch.startKeys(model.firstRun) }
    val stage = rememberStageHolder(markAtLaunch)
    val haptics = rememberHaptics()
    LaunchedEffect(stage) { if (stage.intro.showing) stage.intro.play { haptics.tick(0.4f) } }
    OpenPlaces(nav, { model.updatePage }, launch)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.resumed() }
    val ui by model.state.collectAsStateWithLifecycle()
    CompanionAsk(ui.connectedAddress, model::asksForCompanion)

    CompositionLocalProvider(LocalStage provides stage, LocalBack provides nav::back) {
        // The one stage under every screen: those that show the pair leave it a hole and say where it goes.
        Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
            SharedStage(stage, shown = nav.current is PairKey)
            NavDisplay(
                backStack = nav.backStack,
                onBack = nav::back,
                // Each screen's ViewModels are its own, cleared when it leaves the back stack.
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
                transitionSpec = { dissolve() },
                popTransitionSpec = { dissolveBack() },
                predictivePopTransitionSpec = { dissolveUnderFinger() },
                entryProvider = entryProvider {
                    homeEntries(nav, model::onboarded, model::connect)
                    assistantEntries(nav)
                    captureEntries(nav)
                    featureEntries(nav)
                    settingsEntries(nav)
                },
            )
            MarkOverlay(stage)
        }
    }
}

/**
 * Opens the place of the activity's later intents over whatever is showing: Navigation 3 leaves intents to the app.
 * The launch place is in the first back stack, but for the update page, which is not a screen.
 */
@Composable
private fun OpenPlaces(nav: Navigator, updatePage: () -> String?, launch: Destination?) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val open by rememberUpdatedState { place: Destination ->
        // The update notification comes here, not to the browser: a PendingIntent stays explicit.
        place.navKey()?.let(nav::show) ?: updatePage()?.let { context.openLink(it) }
    }
    // Saveable: once, not again after the process comes back.
    var linkOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (launch != null && launch.navKey() == null && !linkOpened) {
            linkOpened = true
            open(launch)
        }
    }
    DisposableEffect(activity) {
        val listener = Consumer<Intent> { intent -> intent.place()?.let(open) }
        activity.addOnNewIntentListener(listener)
        onDispose { activity.removeOnNewIntentListener(listener) }
    }
}

/** Connected glasses, with Visor in front: the moment to ask for them as companion device. */
@Composable
private fun CompanionAsk(address: String?, asksForCompanion: (String) -> Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}
    // Each time they connect, and again on coming back to Visor while they are.
    LaunchedEffect(lifecycle, address) {
        if (address == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (asksForCompanion(address)) context.associateCompanion(address, { dialog.launch(IntentSenderRequest.Builder(it).build()) }) {}
        }
    }
}
