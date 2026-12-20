package com.macedonga.visor.presentation.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import com.macedonga.visor.R
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.asHeading
import com.macedonga.visor.presentation.theme.Visor

/** Back, for whichever page is on top. The nav graph provides it. */
val LocalBack = staticCompositionLocalOf<() -> Unit> { {} }

/** The shade under a page's top bar once the list leaves the top: solid behind the title, fading only below the bar. */
@Composable
fun BarShade(scrolled: () -> Float) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val shown by animateFloatAsState(if (scrolled() > 0.05f) 1f else 0f, tween(180), label = "bar")
    val solid = (top + BAR) / (top + BAR + BAR_FADE)
    val canvas = Visor.colors.canvas
    Box(
        Modifier
            .fillMaxWidth()
            .height(top + BAR + BAR_FADE)
            .graphicsLayer { alpha = shown }
            .background(Brush.verticalGradient(0f to canvas, solid to canvas, 1f to Color.Transparent)),
    )
}

/** Back and the page's name beside it, on one line: a long name comes down a few sizes rather than breaking. */
@Composable
fun TopBar(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val back = LocalBack.current
    Row(
        modifier.fillMaxWidth().statusBarsPadding().height(BAR).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundIcon(VisorIcons.ChevronLeft, stringResource(R.string.settings_back), back)
        BasicText(
            title,
            style = Visor.type.title.copy(color = Visor.colors.textPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = Visor.type.title.fontSize, stepSize = 1.sp),
            modifier = Modifier.weight(1f).asHeading().padding(start = 4.dp, end = 8.dp),
        )
        actions()
    }
}

internal val BAR = 56.dp
private val BAR_FADE = 28.dp
internal val SIDE = 24.dp
val CARD_RADIUS = 18.dp

/** [read] again each time the screen resumes. */
@Composable
fun <T> rememberOnResume(read: () -> T): MutableState<T> {
    val state = remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state.value = read()
    }
    return state
}
