package com.macedonga.visor.presentation.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.model.settings.same
import com.macedonga.visor.presentation.common.Haptics
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.components.BAR
import com.macedonga.visor.presentation.components.BarShade
import com.macedonga.visor.presentation.components.LocalRowHost
import com.macedonga.visor.presentation.components.NoticePill
import com.macedonga.visor.presentation.components.PageNotice
import com.macedonga.visor.presentation.components.RowHost
import com.macedonga.visor.presentation.components.TopBar
import com.macedonga.visor.presentation.stage.LightPool
import com.macedonga.visor.presentation.stage.LocalStage
import com.macedonga.visor.presentation.stage.StageHolder
import com.macedonga.visor.presentation.stage.StageLight
import com.macedonga.visor.presentation.stage.look
import com.macedonga.visor.presentation.stage.nod
import com.macedonga.visor.presentation.stage.shake
import com.macedonga.visor.presentation.stage.statusAway
import com.macedonga.visor.presentation.theme.Visor
import kotlinx.coroutines.launch

/** What every settings row reads: the settings, the pair's model, readiness, the page's notice and the details sheet. */
class PageHost(
    private val model: SettingsHostViewModel,
    override val haptics: Haptics,
    val state: SettingsState,
    val product: Int?,
    val ready: Boolean,
    override val notice: PageNotice,
    val engineering: Boolean = false,
    val openDetails: (String) -> Unit,
) : RowHost {
    val settings: SettingsMap get() = model.map

    /** The value in force for [key]. */
    fun value(key: String) = model.value(key)

    /** Write [value] as text. False when it cannot be sent. */
    fun write(key: String, value: String) = model.write(key, value)

    fun isPinned(id: String) = model.isPinned(id)

    fun togglePin(id: String) = model.togglePin(id)

    /** One of Visor's own switches. */
    fun toggle(id: String) = model.toggle(id)
}

val LocalHost = staticCompositionLocalOf<PageHost> { error("no settings page above this row") }

/** The frame under every settings screen: rows' host, light, write nods, notice and details; [seeThrough] leaves the canvas out. */
@Composable
fun SettingsHost(model: SettingsHostViewModel = hiltViewModel(), seeThrough: Boolean = false, engineering: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val colors = Visor.colors
    val stage = LocalStage.current
    val haptics = rememberHaptics()
    val ui by model.state.collectAsStateWithLifecycle()
    val ready = ui.glasses.link == LinkState.READY
    // A page opened with the glasses ready reads them.
    LaunchedEffect(Unit) { if (ready) model.readSettings() }
    StageLight(ui.glasses.statusAway(live = false, last = stage.mood).look(colors))
    Nods(ui.settings, model.map, stage, haptics)

    val notice = remember { PageNotice() }
    var details by remember { mutableStateOf<String?>(null) }
    val host = remember(ui.settings, ui.product, ready, engineering) {
        PageHost(model, haptics, ui.settings, ui.product, ready, notice, engineering) { key ->
            haptics.tick(0.5f)
            details = key
        }
    }
    CompositionLocalProvider(LocalHost provides host, LocalRowHost provides host) {
        Box(if (seeThrough) Modifier.fillMaxSize() else Modifier.fillMaxSize().background(colors.canvas)) {
            content()
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            NoticePill(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 20.dp))
        }
        details?.let { key -> SettingDetails(key, onDismiss = { details = null }) }
    }
}

/** A settings page: back and title in a bar that darkens on scroll, then the rows. */
@Composable
fun SettingsPage(
    title: String,
    light: Float = 0.55f,
    list: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    sheet: @Composable () -> Unit = {},
    engineering: Boolean = false,
    content: LazyListScope.() -> Unit,
) = SettingsHost(engineering = engineering) {
    val stage = LocalStage.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val fadePx = with(density) { 160.dp.toPx() }
        val scrolled by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / fadePx).coerceIn(0f, 1f) } }

        if (light > 0f) {
            LightPool(
                stage.light, Offset(0.5f, 0.1f), Size(0.6f, 0.3f), Size(0.001f, 0.001f),
                Modifier.fillMaxWidth().height(maxWidth * 0.95f).graphicsLayer { alpha = light * (1f - scrolled * 0.85f) },
            )
        }

        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = top + BAR, bottom = bottom + 48.dp),
        ) {
            item(key = "page-head") { Spacer(Modifier.height(12.dp)) }
            content()
        }

        BarShade { scrolled }
        TopBar(title, actions = actions)
    }
    sheet()
}

/** The pair nods when a write is kept and shakes its head when one is refused. */
@Composable
private fun Nods(settings: SettingsState, map: SettingsMap, stage: StageHolder, haptics: Haptics) {
    val latest by rememberUpdatedState(settings)
    LaunchedEffect(Unit) {
        var before = latest
        snapshotFlow { latest }.collect { now ->
            val settled = before.pending.keys - now.pending.keys - before.quiet
            val refused = now.kept - before.kept - now.quiet
            if (refused.isNotEmpty()) {
                stage.light.flicker()
                haptics.error()
                launch { stage.pose.shake() }
            } else if (settled.any { key -> key !in now.kept && (map.catalogue[key]?.kind).same(now.stored[key] ?: map.catalogue[key]?.default, before.pending.getValue(key)) }) {
                stage.light.pulse(0.55f)
                haptics.tick(0.35f)
                launch { stage.pose.nod() }
            }
            before = now
        }
    }
}
