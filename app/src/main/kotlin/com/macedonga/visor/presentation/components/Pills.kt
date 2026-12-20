package com.macedonga.visor.presentation.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.asHeading
import com.macedonga.visor.presentation.common.switchRow
import com.macedonga.visor.presentation.theme.SETTLE_EASE
import com.macedonga.visor.presentation.theme.Visor

/** The mark of a choice among several: a white disc with a check when chosen, an empty ring when not. */
@Composable
fun ChoiceMark(chosen: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (chosen) Color.White else Color.Transparent)
            .border(1.5.dp, if (chosen) Color.White else Visor.colors.textTertiary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (chosen) Icon(VisorIcons.Check, null, Modifier.size(16.dp), tint = Color.Black)
    }
}

/** Waiting on the glasses: a short arc turning. */
@Composable
fun Spinner(modifier: Modifier = Modifier) {
    ProgressRing(null, modifier.size(18.dp))
}

@Composable
fun RoundIcon(
    icon: ImageVector,
    description: String?,
    onClick: () -> Unit,
    size: Dp = 48.dp,
    background: Color = Color.Transparent,
    tint: Color = Visor.colors.textPrimary,
    /** For a toggle: whether it is on. */
    selected: Boolean? = null,
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier)
            .clickable(interactionSource = null, indication = ripple(color = tint), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(22.dp), tint = tint)
    }
}

/** How far something has come, or a turning arc before it starts. */
@Composable
fun ProgressRing(progress: Float?, modifier: Modifier = Modifier, color: Color = Color.White) {
    val spin = rememberInfiniteTransition(label = "spin")
    val turn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "turn")
    val shown by animateFloatAsState(progress ?: 0f, tween(300), label = "progress")
    val spinning = progress == null || progress <= 0f
    Canvas(modifier.then(if (progress != null && progress > 0f) Modifier.progressSemantics(progress) else Modifier.progressSemantics())) {
        val stroke = size.minDimension * 0.09f
        drawCircle(color.copy(alpha = 0.25f), radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
        drawArc(
            color, if (spinning) turn else -90f, if (spinning) 80f else 360f * shown, false,
            topLeft = Offset(stroke, stroke), size = Size(size.width - 2 * stroke, size.height - 2 * stroke), style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** How far something has come: a thin track filling white. */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val shown = fraction.coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(Visor.colors.control).progressSemantics(shown)) {
        Box(Modifier.fillMaxWidth(shown).fillMaxHeight().background(Color.White))
    }
}

/** A switch that only shows: its row takes the tap, so the whole row is the target. */
@Composable
fun VisorSwitch(on: Boolean) {
    val colors = Visor.colors
    Switch(
        checked = on,
        onCheckedChange = null,
        // Its row carries the state for TalkBack (switchRow); the switch itself is only drawn.
        modifier = Modifier.padding(start = 12.dp).clearAndSetSemantics {},
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.Black, checkedTrackColor = Color.White, checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = colors.textSecondary, uncheckedTrackColor = colors.control, uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun <T> Pills(options: List<Pair<T, String>>, selected: T?, on: Color = Visor.colors.raised, onPick: (T) -> Unit) {
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            val chosen = value == selected
            val back by animateColorAsState(if (chosen) Color.White else on, tween(180), label = "pill")
            val ink = if (chosen) Color.Black else Visor.colors.textPrimary
            Text(
                label,
                style = Visor.type.label,
                color = ink,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(back)
                    .selectable(selected = chosen, interactionSource = null, indication = ripple(color = ink), role = Role.RadioButton) { onPick(value) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}

/** A white pill: the one kind of button that asks for something. Quiet ones are grey. */
@Composable
fun ActionPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, quiet: Boolean = false, enabled: Boolean = true) {
    val ink = if (quiet) Visor.colors.textPrimary else Color.Black
    Text(
        text,
        style = Visor.type.label,
        color = ink,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(50))
            .background(if (quiet) Visor.colors.control else Color.White)
            .clickable(interactionSource = null, indication = ripple(color = ink), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

/** ActionPill's tall form, for a step's or a sheet's answer; the caller gives it its width. */
@Composable
fun WidePill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, quiet: Boolean = false, enabled: Boolean = true, busy: Boolean = false) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val give by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.6f, stiffness = 700f), label = "press")
    val shown by animateFloatAsState(if (enabled || busy) 1f else 0.4f, tween(260), label = "enabled")
    val ink = if (quiet) Visor.colors.textPrimary else Visor.colors.canvas
    Box(
        modifier
            .heightIn(min = 52.dp)
            .graphicsLayer {
                scaleX = give
                scaleY = give
                alpha = shown
            }
            .clip(RoundedCornerShape(50))
            .background(if (quiet) Visor.colors.control else Visor.colors.textPrimary)
            .clickable(interactionSource = touch, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            ProgressRing(null, Modifier.size(20.dp), color = ink)
        } else {
            AnimatedContent(
                targetState = text,
                transitionSpec = {
                    (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(tween(320, easing = SETTLE_EASE)) { it / 2 })
                        .togetherWith(fadeOut(tween(140)) + slideOutVertically(tween(220)) { -it / 2 })
                },
                label = "label",
            ) { words ->
                Text(words, style = Visor.type.body, color = ink, textAlign = TextAlign.Center)
            }
        }
    }
}

/** A step's words, as the setup's pages have them, and what moves it on. */
@Composable
fun StoryWords(title: String, body: String?, action: (@Composable () -> Unit)? = null) {
    Text(title, style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
    if (body != null) Text(body, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
    if (action != null) Box(Modifier.padding(top = 28.dp)) { action() }
}

/** One answer of several, a raised pill. */
@Composable
fun ChoicePill(text: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp)).background(Visor.colors.raised)
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, style = Visor.type.body, color = Visor.colors.textPrimary)
    }
}

/** What was just deleted, and Undo; null hides it, keeping the last words while it fades. */
@Composable
fun UndoPill(text: String?, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Visor.colors
    var last by remember { mutableStateOf("") }
    if (text != null) last = text
    AnimatedVisibility(
        text != null,
        modifier,
        enter = fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 500f)) { it / 2 },
        exit = fadeOut(tween(160)),
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(colors.raised).padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(last, style = Visor.type.label, color = colors.textSecondary)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.undo),
                style = Visor.type.label,
                color = colors.textPrimary,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onUndo).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}
