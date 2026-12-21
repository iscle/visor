package com.macedonga.visor.presentation.home

import android.Manifest
import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.tappableElementIgnoringVisibility
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.GlassesFacts
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesStatus
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.PAIR_NAME_MAX
import com.macedonga.visor.domain.model.glasses.hasCamera
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.glasses.isDisplayProduct
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.glasses.restingStatus
import com.macedonga.visor.domain.model.glasses.status
import com.macedonga.visor.domain.model.media.moments
import com.macedonga.visor.presentation.common.REPO_URL
import com.macedonga.visor.presentation.common.openAppPage
import com.macedonga.visor.presentation.common.openLink
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.common.rememberTrailingFold
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.TextSheet
import com.macedonga.visor.presentation.display.DisplayShelf
import com.macedonga.visor.presentation.display.DisplayTool
import com.macedonga.visor.presentation.gallery.rememberImportGate
import com.macedonga.visor.presentation.settings.Need
import com.macedonga.visor.presentation.stage.Choreography
import com.macedonga.visor.presentation.stage.FrameModel
import com.macedonga.visor.presentation.stage.HOME_STRIP
import com.macedonga.visor.presentation.stage.HOME_STRIP_SCALE
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.STAGE_ASPECT
import com.macedonga.visor.presentation.stage.SheetShape
import com.macedonga.visor.presentation.stage.StageLight
import com.macedonga.visor.presentation.stage.StagePages
import com.macedonga.visor.presentation.stage.closed
import com.macedonga.visor.presentation.stage.ghostLook
import com.macedonga.visor.presentation.stage.liveliness
import com.macedonga.visor.presentation.stage.look
import com.macedonga.visor.presentation.stage.modelled
import com.macedonga.visor.presentation.stage.stageSpot
import com.macedonga.visor.presentation.stage.turnsThePair
import com.macedonga.visor.presentation.stage.variants
import com.macedonga.visor.presentation.theme.SETTLE_EASE
import com.macedonga.visor.presentation.theme.SHEET_RADIUS
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.allows
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How long after an import or a Live the glasses count as here while Bluetooth comes back. */
internal const val SETTLE_MS = 25_000L

/** What the home reads coming back to it, set by the screens it opened. */
class HomeReturn {
    /** The home has played its entrance in this process; coming back to it plays nothing. */
    var entered = false

    /** The Live view left the pair where the open home has it: the home comes back scrolled to the top. */
    var toTop = false

    /** A Live stream has just closed: the home counts the glasses as here while Bluetooth comes back. */
    var fromLive = false
}

/** The glasses under their light, held at the top while the feed scrolls beneath them and the pair draws back. */
@Composable
fun HomeScreen(
    returning: HomeReturn,
    onSetUp: () -> Unit,
    onChangeOwner: (address: String?) -> Unit,
    onMedia: () -> Unit,
    onLive: () -> Unit,
    onMetaAi: () -> Unit,
    onSettings: () -> Unit,
    onDisplayTool: (DisplayTool) -> Unit = {},
    model: HomeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val ui by model.state.collectAsStateWithLifecycle()
    // Every pair set up here; the stage shows one at a time and a drag goes to the next.
    val ours =
        ui.band.takeIf { b -> b.battery != null && ui.bands.any { it.serial == b.serial && it.glasses == ui.currentPair } }
    // The page shown: a pair's serial, null for the pair Visor is for, or ADD_PAGE after the last pair.
    var page by remember { mutableStateOf<String?>(null) }
    val adding = page == ADD_PAGE && ui.pairs.isNotEmpty()
    val shownIndex = if (adding) ui.pairs.size else ui.pairs.indexOfFirst {
        it.serial == (page ?: ui.currentPair)
    }
    val shown = ui.pairs.getOrNull(shownIndex)
    // A pair that is not the one Visor is for: it shows as last heard from, and can be connected.
    val other = shown != null && ui.currentPair != null && shown.serial != ui.currentPair
    // Away from the pair Visor is for, its Live, Meta AI and settings are not this page's.
    val elsewhere = other || adding
    val shownSeen = shown?.let { ui.seen[it.serial] }
    val lastFacts =
        (if (elsewhere) shownSeen else ui.currentPair?.let(ui.seen::get))?.facts ?: GlassesFacts()
    var renaming by remember { mutableStateOf<String?>(null) }
    val forced = ui.forcedMood
    val variant = ui.forcedVariant
    val haptics = rememberHaptics()
    val stage = LocalStage.current
    HideGestureHandle()
    // Only the launch gets an entrance: coming back from another screen, the home is simply there as it was.
    val firstVisit = remember { !returning.entered }
    LaunchedEffect(Unit) { returning.entered = true }
    val entrance = rememberEntrance(firstVisit)

    var allowed by remember { mutableStateOf(context.allows(Manifest.permission.BLUETOOTH_CONNECT)) }
    val activity = LocalActivity.current
    // Refused for good, Android asks no more: the next tap on Allow opens Visor's own page, not this answer.
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            allowed = context.allows(Manifest.permission.BLUETOOTH_CONNECT)
            val connect = Manifest.permission.BLUETOOTH_CONNECT
            refused =
                !allowed && result[connect] == false && activity?.shouldShowRequestPermissionRationale(
                    connect
                ) == false
        }
    // The model connects and keeps the battery fresh while the home is in view; it only hears what the screen knows.
    LifecycleResumeEffect(allowed) {
        model.shown(allowed)
        onPauseOrDispose { model.hidden() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = context.allows(Manifest.permission.BLUETOOTH_CONNECT)
        model.refresh()
    }
    val ready = ui.glasses.link == LinkState.READY
    // Disconnected by hand: the pill offers Connect.
    val disconnected = allowed && ui.paired == true && !ui.running && ui.stoppedByUser

    val fresh = ui.fresh
    var leaving by remember { mutableStateOf(false) }
    val shownImport = ui.importShown
    val importing = shownImport is ImportShown.Transferring || shownImport is ImportShown.Finished
    val transferring = shownImport is ImportShown.Transferring
    // The set of the last import, for the waiting page sliding out after it.
    var lastSet by remember { mutableStateOf(shownImport.set) }
    LaunchedEffect(shownImport) { if (shownImport != ImportShown.Idle) lastSet = shownImport.set }
    // The waiting page stays while there is something to import; before it goes it slides out of sight.
    val wantsWaiting = transferring || (!importing && fresh.isNotEmpty())
    var hadWaiting by remember { mutableStateOf(wantsWaiting) }
    LaunchedEffect(wantsWaiting) {
        if (hadWaiting && !wantsWaiting) leaving = true
        hadWaiting = wantsWaiting
    }
    // Only the connected pair's page slides the waiting page out; elsewhere it is simply gone.
    LaunchedEffect(elsewhere, leaving) { if (elsewhere && leaving) leaving = false }
    val gate = rememberImportGate()
    val onImport = { haptics.toggle(); gate { model.importAllNew() } }

    // Sticky: the session clears its failure at every retry, so only a ready link clears this.
    var unanswered by remember { mutableStateOf(false) }
    LaunchedEffect(ui.glasses.link, ui.glasses.failure) {
        if (ui.glasses.link == LinkState.READY) unanswered = false
        else if (ui.glasses.failure != null || ui.glasses.link == LinkState.LOST) unanswered = true
    }
    // The Live view pauses Bluetooth too; until it is back the glasses are as present as they were on Wi-Fi.
    val backFromLive = remember { returning.fromLive.also { returning.fromLive = false } }
    var liveSettling by remember { mutableStateOf(backFromLive) }
    var wasLive by remember { mutableStateOf(ui.live || backFromLive) }
    LaunchedEffect(ui.live) {
        if (wasLive && !ui.live) {
            liveSettling = true
            withTimeoutOrNull(SETTLE_MS) { snapshotFlow { ui.glasses.link }.first { it == LinkState.READY } }
            liveSettling = false
        }
        wasLive = ui.live
    }
    val mood = forced ?: when {
        ui.paired == false || adding -> GlassesStatus.ABSENT
        other -> when {
            ui.peeking == shown?.serial -> GlassesStatus.SEARCHING
            shownSeen?.inCase == true -> GlassesStatus.IN_CASE
            shownSeen?.folded == true -> GlassesStatus.ASLEEP
            else -> GlassesStatus.FAR
        }

        transferring -> GlassesStatus.IMPORTING
        ui.live && ui.glasses.link != LinkState.READY -> GlassesStatus.RECORDING
        (shownImport != ImportShown.Idle || liveSettling) && ui.glasses.link != LinkState.READY -> GlassesStatus.CONNECTED
        disconnected -> ui.lastPosture.restingStatus(ui.nearby)
        // Once a try goes unanswered, the home keeps one word, from how the glasses were when they went quiet.
        ui.glasses.link != LinkState.READY && ui.glasses.target != null && unanswered -> ui.lastPosture.restingStatus(ui.nearby
        )

        else -> ui.glasses.status(ui.live)
    }
    val colors = Visor.colors
    // At launch the light comes up from dark.
    LaunchedEffect(stage) { if (firstVisit) stage.light.dark() }
    StageLight(if (adding) colors.ghostLook() else mood.look(colors))
    val shownLook = if (other) shown?.let { ui.looks[it.serial] } else ui.look
    // The model is a Wayfarer: another frame, or a pair not connected, shows as Meta pictures it, once Meta has.
    val currentPicture = ui.currentPair?.takeIf { !ui.looks[it].modelled() }?.let(ui.pictures::get)
    val picture = when {
        other -> shown?.let { ui.pictures[it.serial] }
        !shownLook.modelled() -> currentPicture
        else -> null
    }.let { remember(it) { it?.asImageBitmap() } }
    SideEffect {
        // The ghost is any new pair: the plain frame, not this pair's.
        stage.pose.variants = variant?.let(::listOf) ?: (shownLook.takeIf { !adding }).variants()
        stage.pose.model = FrameModel.forProduct(
            if (adding) null else if (other) shown?.let { ui.seen[it.serial]?.product } else ui.selectedProduct
        )
        stage.picture = picture.takeIf { !adding }
    }
    // Other screens show the pair Visor is for; from the add page, a new pair's setup, where the ghost fills in as the model.
    val leavingPicture = rememberUpdatedState(remember(currentPicture) { currentPicture?.asImageBitmap() }.takeIf { !adding })
    DisposableEffect(Unit) {
        onDispose { stage.picture = leavingPicture.value }
    }
    // A pair shown that is not connected gets a quick look at its batteries.
    LaunchedEffect(shown?.serial, other) {
        if (other && shown != null) model.peek(shown.serial)
    }
    DisposableEffect(Unit) { onDispose { model.stopPeek() } }
    // Other screens that show the pair take its mood and hinge from here.
    SideEffect {
        stage.mood = mood
        stage.lastFolded = ui.lastPosture.folded
    }
    Choreography(
        if (elsewhere) GlassesState() else ui.glasses,
        mood,
        stage.light,
        stage.pose,
        haptics::connected,
        haptics::shutter
    )

    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (returning.toTop) {
            returning.toTop = false
            list.requestScrollToItem(0)
        }
    }
    val density = LocalDensity.current
    // The pair is the one stage's, under this screen: the home leaves it a hole at the top and says where it goes.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stageHeight = maxWidth / STAGE_ASPECT
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val strip = top + HOME_STRIP
        val fullPx = with(density) { stageHeight.toPx() }
        val stripPx = with(density) { strip.toPx() }
        val topPx = with(density) { top.toPx() }
        val screenPx = with(density) { maxHeight.toPx() }
        // How folded the stage is: it trails the feed and settles after it.
        val fold by rememberTrailingFold(fullPx - stripPx) {
            if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else fullPx
        }
        // Folded, the pair sits small in the middle of the strip, clear of the camera cut-out; at launch it fades in.
        val spot = stageSpot(
            closed = when {
                adding -> false
                elsewhere -> GlassesState().closed(mood, shownSeen?.folded ?: true)
                else -> ui.glasses.closed(mood, ui.lastPosture.folded)
            },
            liveliness = if (adding) GHOST_LIVELINESS else mood.liveliness(),
            ghost = adding,
        ) {
            folding(fullPx, stripPx, fold, HOME_STRIP_SCALE, topPx + (stripPx - topPx) / 2)
            alpha = entrance.entranceAlpha(STAGE_FADE_FROM_MS, STAGE_FADE_MS)
        }
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val sheetTop = remember {
            derivedStateOf {
                list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "stage" }
                    ?.let { (it.offset + it.size).toFloat() } ?: Float.NEGATIVE_INFINITY
            }
        }
        LazyColumn(
            state = list,
            // The sheet: its rounded top rides on the cards up to the stage, then docks under the stage's edge.
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val restTop = maxOf(sheetTop.value, fullPx - fold * (fullPx - stripPx))
                    // Down while another screen has the pair, coming up as it comes back here.
                    translationY = (1f - stage.shown(spot)) * (screenPx - restTop)
                    clip = true
                    shape = SheetShape(restTop, SHEET_RADIUS.toPx())
                }
                .drawBehind { drawRect(colors.surface) },
            contentPadding = PaddingValues(bottom = bottom + 24.dp),
        ) {
            // The open stage's room as the first item, so the feed moves only with the finger, never with the fold.
            item(key = "stage") { Spacer(Modifier
                .fillMaxWidth()
                .height(stageHeight)) }
            // At rest the moments and the four numbers fill the screen under the stage; the rest of the feed waits below.
            val memories = ui.shots.moments()
            // The waiting captures are the connected pair's: not on another pair's page.
            val waitingPage: (@Composable (Modifier) -> Unit)? =
                if (!elsewhere && (wantsWaiting || leaving)) {
                    { m ->
                        val waiting = when {
                            shownImport != ImportShown.Idle && (importing || leaving) -> shownImport.set
                            leaving -> lastSet
                            else -> fresh
                        }
                        WaitingCard(
                            waiting,
                            ui.previews,
                            transferring || leaving,
                            if (leaving) 1f else (shownImport as? ImportShown.Transferring)?.progress ?: 0f,
                            onImport,
                            m,
                            ui.problem,
                            ui.overBluetooth,
                            ready
                        )
                    }
                } else null
            item(key = "hero") {
                val here = (ready && ui.glasses.deviceState != null) || importing
                val lastCapture = if (elsewhere) null else listOfNotNull(
                    ui.shots.firstOrNull()?.takenAt,
                    ui.captures.mapNotNull { it.takenAtMillis }.maxOrNull()
                ).maxOrNull()
                val pages = memories.isNotEmpty() || waitingPage != null
                // With no moments yet, the first waiting page grows the block to the screen; the last one going shrinks it back.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .animateContentSize(spring(dampingRatio = 0.9f, stiffness = 220f))
                        .then(if (pages) Modifier.height(maxHeight - stageHeight) else Modifier),
                ) {
                    AnimatedVisibility(
                        visible = pages,
                        modifier = Modifier.weight(1f, fill = false),
                        enter = fadeIn(tween(420, delayMillis = 120)) + expandVertically(
                            spring(
                                dampingRatio = 0.9f,
                                stiffness = 220f
                            )
                        ),
                        exit = fadeOut(tween(200)) + shrinkVertically(
                            spring(
                                dampingRatio = 0.9f,
                                stiffness = 220f
                            )
                        ),
                    ) {
                        Memories(
                            memories,
                            onMedia,
                            Modifier
                                .fillMaxSize()
                                .padding(top = GAP)
                                .appear(entrance, 1),
                            waitingPage,
                            waitingCount = if (elsewhere) 0 else fresh.size,
                            leaving = leaving && !elsewhere,
                            onLeft = { leaving = false },
                        )
                    }
                    // Nothing to describe with no pair set up, or on the page for adding one.
                    AnimatedVisibility(
                        visible = ui.paired != false && !adding,
                        enter = fadeIn(tween(220)) + expandVertically(
                            spring(
                                dampingRatio = 0.9f,
                                stiffness = 220f
                            )
                        ),
                        exit = fadeOut(tween(160)) + shrinkVertically(
                            spring(
                                dampingRatio = 0.9f,
                                stiffness = 220f
                            )
                        ),
                    ) {
                        Facts(
                            lastFacts,
                            live = here && !elsewhere,
                            lastCapture = lastCapture,
                            modifier = Modifier
                                .padding(top = GAP)
                                .appear(entrance, 2)
                        )
                    }
                    Spacer(Modifier.height(FOOT))
                }
            }
            // The Display's tools, for a Display: known by its build while connected, by what it last said while away.
            if (!elsewhere && ((ui.glasses.buildInfo?.build).isDisplayBuild() || ui.selectedProduct.isDisplayProduct())) {
                item(key = "display") {
                    DisplayShelf(
                        onDisplayTool,
                        Modifier
                            .padding(top = 4.dp, bottom = 8.dp)
                            .appear(entrance, 4)
                    )
                }
            }
            item(key = "places") {
                val camera =
                    elsewhere || ((ui.glasses.buildInfo?.build).productId() ?: ui.selectedProduct).hasCamera()
                Places(
                    onMedia,
                    onLive,
                    onMetaAi,
                    onSettings,
                    Modifier.appear(entrance, 5),
                    forThisPair = !elsewhere,
                    camera = camera
                )
            }
        }

        // Where the stage is: the feed's room above the sheet, where a drag scrolls the feed or turns the pair.
        Box(
            Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val h = (fullPx - fold * (fullPx - stripPx)).toInt()
                    val placeable =
                        measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                    layout(placeable.width, h) { placeable.place(0, 0) }
                }
                .scrollable(list, Orientation.Vertical, reverseDirection = true)
                .turnsThePair(
                    // The pairs, then the page for adding one.
                    pages = if (ui.pairs.isNotEmpty() && shownIndex >= 0) StagePages(
                        can = { d -> shownIndex + d in 0..ui.pairs.size },
                        go = { d -> page = ui.pairs.getOrNull(shownIndex + d)?.serial ?: ADD_PAGE },
                    ) else null,
                ) { haptics.tick(0.35f) },
        ) {
            val fade = Modifier.graphicsLayer {
                alpha = (1f - (fold * 2.5f).coerceIn(0f, 1f)) * stage.shown(spot)
            }
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .then(fade)
                    .appear(entrance, 0)
            ) {
                Greeting(ui.firstName)
                // Which pair this is; a tap names it.
                if (shown != null) {
                    PairName(
                        pairName(shownSeen, ui.looks[shown.serial]),
                        { renaming = shown.serial },
                        Modifier.padding(top = 2.dp)
                    )
                }
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (ui.pairs.isNotEmpty()) 0.dp else 26.dp)
                    .then(fade)
                    .appear(entrance, 0),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Paging, the old page's capsule gives way to the new one from the side the swipe came from.
                AnimatedContent(
                    targetState = if (adding) ADD_PAGE else shown?.serial,
                    transitionSpec = {
                        val order =
                            { key: String? -> if (key == ADD_PAGE) ui.pairs.size else ui.pairs.indexOfFirst { it.serial == key } }
                        val step = if (order(targetState) >= order(initialState)) 1 else -1
                        (fadeIn(tween(260, delayMillis = 60)) + slideInHorizontally(
                            tween(
                                340,
                                easing = SETTLE_EASE
                            )
                        ) { step * it / 4 })
                            .togetherWith(
                                fadeOut(tween(140)) + slideOutHorizontally(
                                    tween(
                                        220,
                                        easing = SETTLE_EASE
                                    )
                                ) { -step * it / 4 })
                            .using(SizeTransform(clip = false))
                    },
                    contentAlignment = Alignment.BottomCenter,
                    label = "pair page",
                ) { key ->
                    val pair = ui.pairs.firstOrNull { it.serial == key }
                    when {
                        key == ADD_PAGE && ui.pairs.isNotEmpty() -> ActionPill(
                            stringResource(R.string.glasses_set_up_new),
                            onSetUp
                        )

                        pair != null && ui.currentPair != null && pair.serial != ui.currentPair -> OtherPairPill(
                            if (pair.serial == shown?.serial) mood else GlassesStatus.FAR,
                            ui.seen[pair.serial],
                            peeking = ui.peeking == pair.serial,
                            onConnect = if (ui.live || importing) null else ({
                                haptics.toggle()
                                model.connect(pair.serial)
                            }),
                        )

                        disconnected -> ActionPill(stringResource(R.string.glasses_connect), {
                            haptics.toggle()
                            model.connect()
                        })

                        else -> StatusPill(
                            ui.glasses, mood, ui.lastBattery, paired = ui.paired, allowed = allowed,
                            onAllow = {
                                if (refused) context.openAppPage() else ask.launch(
                                    Need.NEARBY.ask(
                                        context
                                    )
                                )
                            }, onSetUp = onSetUp, onChangeOwner = onChangeOwner,
                            band = ui.glasses.deviceState?.bandBattery ?: ours?.battery,
                            bandCharging = ui.glasses.deviceState?.bandCharging
                                ?: (ours?.charging == true),
                        )
                    }
                }
                if (ui.pairs.isNotEmpty()) {
                    val names = ui.pairs.map { pairName(ui.seen[it.serial], ui.looks[it.serial]) }
                    PairPager(
                        names,
                        shownIndex,
                        onGo = { i -> page = ui.pairs.getOrNull(i)?.serial ?: ADD_PAGE })
                }
            }
            renaming?.let { serial ->
                TextSheet(
                    stringResource(R.string.glasses_name), ui.seen[serial]?.name.orEmpty(),
                    onSave = { model.rename(serial, it.trim()) },
                    onDismiss = { renaming = null },
                    hint = pairName(null, ui.looks[serial]),
                    valid = { it.isNotBlank() },
                    filter = { it.take(PAIR_NAME_MAX) },
                )
            }
        }
    }

    // Once in a while, a few seconds into Home, the ask for a star.
    var starShown by remember { mutableStateOf(false) }
    LaunchedEffect(ui.paired) { if (ui.paired == true) model.starOpened() }
    LaunchedEffect(ui.starDue) {
        if (ui.starDue) {
            delay(STAR_DELAY_MS)
            starShown = true
        }
    }
    if (starShown && ui.starDue) {
        StarSheet(
            onOk = {
                context.openLink(REPO_URL)
                model.starNever()
            },
            onLater = model::starLater,
            onNever = model::starNever,
        )
    }
}

/** Under gesture navigation the home runs to the bottom edge with no handle; leaving it brings the handle back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HideGestureHandle() {
    val view = LocalView.current
    val density = LocalDensity.current
    // A bar at the bottom that takes no taps is the gesture handle; the 3-button bar takes them.
    val gestures = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density) > 0 &&
            WindowInsets.tappableElementIgnoringVisibility.getBottom(density) == 0
    LifecycleResumeEffect(view, gestures) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (gestures) {
            bars?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.navigationBars())
        }
        onPauseOrDispose { bars?.show(WindowInsetsCompat.Type.navigationBars()) }
    }
}

private const val STAGE_FADE_FROM_MS = 60f
private const val STAGE_FADE_MS = 900f

/** Space between blocks on the sheet. */
private val GAP = 16.dp

/** The air under the four numbers when they close the screen. */
private val FOOT = 20.dp

/** The home's page after the last pair, for setting up another. */
private const val ADD_PAGE = "+"

// The ghost on the add page sways more than a pair at rest.
private const val GHOST_LIVELINESS = 1f
private const val STAR_DELAY_MS = 4_000L
