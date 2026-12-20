package com.macedonga.visor.presentation.navigation

import androidx.activity.compose.rememberLauncherForActivityResult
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
import kotlinx.coroutines.flow.Flow

/** The app's graph: the home, and every screen it opens. [places] come from outside: a notification, a shortcut, the tile. */
@Composable
fun VisorNav(places: Flow<Place>, markAtLaunch: Boolean, model: NavViewModel = hiltViewModel()) {
    val nav = rememberNavigator { if (model.firstRun) listOf(HomeKey, OnboardingKey(welcome = true)) else listOf(HomeKey) }
    val stage = rememberStageHolder(markAtLaunch)
    val haptics = rememberHaptics()
    LaunchedEffect(stage) { if (stage.intro.showing) stage.intro.play { haptics.tick(0.4f) } }
    OpenPlaces(places, nav, model)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.resumed() }
    CompanionAsk(model)

    CompositionLocalProvider(LocalStage provides stage, LocalBack provides nav::back) {
        // The one stage under every screen: those that show the pair leave it a hole and say where it goes.
        Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
            SharedStage(stage, shown = nav.current is PairKey)
            NavDisplay(
                backStack = nav.backStack,
                onBack = nav::back,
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

/** Opens each of [places] over whatever is showing. */
@Composable
private fun OpenPlaces(places: Flow<Place>, nav: Navigator, model: NavViewModel) {
    val context = LocalContext.current
    LaunchedEffect(places, nav) {
        places.collect { place ->
            when (place) {
                Place.GALLERY -> nav.show(MediaKey)
                Place.META_AI -> nav.show(MetaAiKey)
                Place.ACCOUNTS -> nav.show(AccountsKey)
                Place.REMINDERS -> nav.show(RemindersKey)
                Place.LIVE -> nav.show(LiveKey)
                // The update notification comes here, not to the browser: a PendingIntent stays explicit.
                Place.UPDATE -> model.updatePage?.let { openLink(context, it) }
            }
        }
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
