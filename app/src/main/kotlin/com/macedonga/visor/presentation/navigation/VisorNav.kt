package com.macedonga.visor.presentation.navigation

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.core.util.Consumer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.presentation.common.openLink
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.components.LocalBack
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.MarkOverlay
import com.macedonga.visor.presentation.stage.SharedStage
import com.macedonga.visor.presentation.stage.rememberStageHolder
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.associateCompanion

/**
 * The app's graph: the home, and every screen it opens, also from outside: a notification, a shortcut, the tile.
 * [launch] is the place the app was started at, null when it was not or when the activity comes back with its state.
 */
@Composable
fun VisorNav(markAtLaunch: Boolean, launch: Place? = null, model: NavViewModel = hiltViewModel()) {
    // The launch place is in the first back stack, so the first frame is already it.
    val nav = rememberNavigator { startOf(model.firstRun, launch) }
    val stage = rememberStageHolder(markAtLaunch)
    val haptics = rememberHaptics()
    LaunchedEffect(stage) { if (stage.intro.showing) stage.intro.play { haptics.tick(0.4f) } }
    OpenPlaces(nav, model, launch)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.resumed() }
    CompanionAsk(model)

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
                    homeEntries(nav, model)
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
private fun OpenPlaces(nav: Navigator, model: NavViewModel, launch: Place?) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val open by rememberUpdatedState { place: Place ->
        // The update notification comes here, not to the browser: a PendingIntent stays explicit.
        keyOf(place)?.let(nav::show) ?: model.updatePage?.let { openLink(context, it) }
    }
    // Saveable: once, not again after the process comes back.
    var linkOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (launch != null && keyOf(launch) == null && !linkOpened) {
            linkOpened = true
            open(launch)
        }
    }
    DisposableEffect(activity) {
        val listener = Consumer<Intent> { intent -> placeOf(intent)?.let(open) }
        activity.addOnNewIntentListener(listener)
        onDispose { activity.removeOnNewIntentListener(listener) }
    }
}

/** Connected glasses, with Visor in front: the moment to ask for them as companion device. */
@Composable
private fun CompanionAsk(model: NavViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.connected.collect { address ->
                if (model.asksForCompanion(address)) associateCompanion(context, address, { dialog.launch(IntentSenderRequest.Builder(it).build()) }) {}
            }
        }
    }
}
