package com.macedonga.visor.presentation.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.settings.changed
import com.macedonga.visor.presentation.common.Haptics
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.asHeading
import com.macedonga.visor.presentation.common.lineLimit
import com.macedonga.visor.presentation.common.rememberHaptics
import com.macedonga.visor.presentation.common.switchRow
import com.macedonga.visor.presentation.theme.Visor
import kotlinx.coroutines.delay

/** What a plain row takes from the page it is on; rows work outside one too. */
interface RowHost {
    val haptics: Haptics
    val notice: PageNotice
}

internal val LocalRowHost = staticCompositionLocalOf<RowHost?> { null }

// Rows straight on a sheet line up with its title and answers at SIDE; on a card they keep the card's own inset.
internal val LocalOnSheet = staticCompositionLocalOf { false }

/** One line at the foot of the page, for a moment. */
class PageNotice {
    var text by mutableStateOf("")
        private set
    var shown by mutableStateOf(false)
        private set
    var at by mutableLongStateOf(0L)
        private set

    fun show(words: String) {
        text = words
        shown = true
        at = System.nanoTime()
    }

    fun clear() {
        shown = false
    }
}

@Composable
internal fun NoticePill(notice: PageNotice, modifier: Modifier) {
    LaunchedEffect(notice.at) {
        if (notice.shown) {
            delay(2_400)
            notice.clear()
        }
    }
    AnimatedVisibility(
        notice.shown,
        modifier,
        enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { it / 2 },
        exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { it / 2 },
    ) {
        Text(
            notice.text,
            style = Visor.type.label,
            color = Visor.colors.textPrimary,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Visor.colors.control).padding(horizontal = 18.dp, vertical = 11.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** A run of rows on a raised card. */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalOnSheet provides false) {
        Column(
            modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised),
            content = content,
        )
    }
}

/** Between two rows on a card, from edge to edge. */
@Composable
fun Hairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Visor.colors.hairline))
}

/** Rows on one card with hairlines between them. */
@Composable
fun Rows(vararg rows: (@Composable () -> Unit)?) {
    val shown = rows.filterNotNull()
    if (shown.isEmpty()) return
    Card {
        shown.forEachIndexed { i, row ->
            if (i > 0) Hairline()
            row()
        }
    }
}

/** One row per item on one card, each keyed by its item so its state stays with it. */
@Composable
fun <T> Rows(items: List<T>, row: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    Card {
        items.forEachIndexed { i, item ->
            key(item) {
                if (i > 0) Hairline()
                row(item)
            }
        }
    }
}

/** [Rows] as lazy items: one per row, the card's corners on the first and last. */
fun <T> LazyListScope.cardItems(items: List<T>, key: (T) -> Any, row: @Composable (T) -> Unit) {
    itemsIndexed(items, key = { _, item -> key(item) }) { i, item ->
        val top = if (i == 0) CARD_RADIUS else 0.dp
        val bottom = if (i == items.lastIndex) CARD_RADIUS else 0.dp
        Column(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
                .background(Visor.colors.raised),
        ) {
            if (i > 0) Hairline()
            row(item)
        }
    }
}

/** A small grey heading over a card. */
@Composable
fun SectionLabel(text: String) {
    val inset = if (LocalOnSheet.current) SIDE else 32.dp
    Text(text, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.asHeading().padding(start = inset, end = inset, top = 28.dp, bottom = 8.dp))
}

/** A note under a card. */
@Composable
fun Footnote(text: String, color: Color = Visor.colors.textSecondary) {
    val inset = if (LocalOnSheet.current) SIDE else 32.dp
    Text(text, style = Visor.type.label, color = color, modifier = Modifier.padding(start = inset, end = inset, top = 8.dp))
}

/** Changed from its default. */
@Composable
fun ChangedDot() {
    Box(Modifier.padding(start = 8.dp).size(6.dp).clip(CircleShape).background(Visor.colors.textSecondary))
}

/** The mono line engineering rows carry: the key the firmware knows, and what the glasses store. */
@Composable
fun KeyLine(text: String) {
    Text(text, style = MONO, color = Visor.colors.textSecondary, maxLines = lineLimit(2), overflow = TextOverflow.Ellipsis)
}

val MONO = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)

/** A row: title, value beside or under it, lines under it and [trailing]; a locked row dims and says why on tap. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowFrame(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    locked: Boolean = false,
    changed: Boolean = false,
    value: String? = null,
    busy: Boolean = false,
    overline: String? = null,
    sub: String? = null,
    keyLine: String? = null,
    problem: String? = null,
    dense: Boolean = false,
    below: (@Composable ColumnScope.() -> Unit)? = null,
    dim: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val host = LocalRowHost.current
    val haptics = host?.haptics ?: rememberHaptics()
    val blocked = stringResource(R.string.settings_locked)
    val tap: (() -> Unit)? = when {
        locked -> ({ haptics.tick(0.3f); host?.notice?.show(blocked) })
        else -> onClick
    }
    val base = if (tap != null || onLongClick != null) {
        Modifier.combinedClickable(onClick = tap ?: onLongClick ?: {}, onLongClick = onLongClick).then(modifier)
    } else modifier
    Column(
        base
            .fillMaxWidth()
            .heightIn(min = if (dense) 48.dp else 56.dp)
            .padding(horizontal = if (LocalOnSheet.current) SIDE else 16.dp, vertical = if (dense) 10.dp else 13.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.alpha(if (locked || dim) 0.4f else 1f), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(14.dp))
            }
            RowText(overline, title, changed, value, sub, keyLine, Modifier.weight(1f))
            if (busy) Spinner(Modifier.padding(start = 12.dp))
            trailing()
        }
        if (below != null) {
            Column(Modifier.alpha(if (locked) 0.4f else 1f).padding(top = 12.dp), content = below)
        }
        if (problem != null) Text(problem, style = Visor.type.label, color = Visor.colors.signal, modifier = Modifier.padding(top = 6.dp))
    }
}

/** A row's words: the value beside the title when both fit, under it when not. */
@Composable
private fun RowText(overline: String?, title: String, changed: Boolean, value: String?, sub: String?, keyLine: String?, modifier: Modifier) {
    val gap = 16.dp
    val line = 2.dp
    Layout(
        contents = listOf(
            {
                Column(verticalArrangement = Arrangement.spacedBy(line)) {
                    if (overline != null) Text(overline, style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = lineLimit(1), overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f, fill = false))
                        if (changed) ChangedDot()
                    }
                }
            },
            { if (value != null) Text(value, style = Visor.type.body, color = Visor.colors.textSecondary) },
            {
                if (sub != null || keyLine != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(line)) {
                        if (sub != null) Text(sub, style = Visor.type.label, color = Visor.colors.textSecondary)
                        if (keyLine != null) KeyLine(keyLine)
                    }
                }
            },
        ),
        modifier = modifier,
    ) { (heads, values, tails), constraints ->
        val width = constraints.maxWidth
        val space = line.roundToPx()
        val h = heads.first()
        val v = values.firstOrNull()
        val t = tails.firstOrNull()
        val inline = v != null && h.maxIntrinsicWidth(Constraints.Infinity) + gap.roundToPx() + v.maxIntrinsicWidth(Constraints.Infinity) <= width
        if (v != null && inline) {
            val vp = v.measure(Constraints(maxWidth = width))
            val textWidth = (width - gap.roundToPx() - vp.width).coerceAtLeast(0)
            val hp = h.measure(Constraints(maxWidth = textWidth))
            val tp = t?.measure(Constraints(maxWidth = textWidth))
            val textHeight = hp.height + (tp?.let { space + it.height } ?: 0)
            val height = maxOf(textHeight, vp.height)
            layout(width, height) {
                val top = (height - textHeight) / 2
                hp.place(0, top)
                tp?.place(0, top + hp.height + space)
                vp.place(width - vp.width, (height - vp.height) / 2)
            }
        } else {
            val hp = h.measure(Constraints(maxWidth = width))
            val vp = v?.measure(Constraints(maxWidth = width))
            val tp = t?.measure(Constraints(maxWidth = width))
            val height = hp.height + listOfNotNull(vp, tp).sumOf { space + it.height }
            layout(width, height) {
                var y = 0
                hp.place(0, y)
                y += hp.height
                vp?.let {
                    y += space
                    it.place(0, y)
                    y += it.height
                }
                tp?.place(0, y + space)
            }
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
    onLongClick: (() -> Unit)? = null,
    locked: Boolean = false,
    changed: Boolean = false,
    sub: String? = null,
    overline: String? = null,
    keyLine: String? = null,
    problem: String? = null,
    dense: Boolean = false,
    busy: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalRowHost.current?.haptics ?: rememberHaptics()
    RowFrame(
        title, onClick = { haptics.toggle(); onChange(!on) }, onLongClick = onLongClick, locked = locked, changed = changed,
        busy = busy, overline = overline, sub = sub, keyLine = keyLine, problem = problem, dense = dense, modifier = Modifier.switchRow(on),
        leading = leading,
    ) { VisorSwitch(on) }
}

/** A value against the right edge (or under the name when it is long), and a chevron when a tap opens something. */
@Composable
fun ValueRow(
    title: String,
    value: String?,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)? = null,
    locked: Boolean = false,
    changed: Boolean = false,
    sub: String? = null,
    overline: String? = null,
    keyLine: String? = null,
    problem: String? = null,
    dense: Boolean = false,
    busy: Boolean = false,
    dim: Boolean = false,
) {
    RowFrame(
        title, onClick = onClick, onLongClick = onLongClick, locked = locked, changed = changed, value = value, busy = busy,
        overline = overline, sub = sub, keyLine = keyLine, problem = problem, dense = dense, dim = dim,
    ) {
        if (onClick != null) Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
    }
}

/** A few short options as pills under the title, the chosen one white. */
@Composable
fun <T> PillsRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T?,
    onPick: (T) -> Unit,
    onLongClick: (() -> Unit)? = null,
    locked: Boolean = false,
    changed: Boolean = false,
    sub: String? = null,
    overline: String? = null,
    keyLine: String? = null,
    problem: String? = null,
    dense: Boolean = false,
    busy: Boolean = false,
) {
    val host = LocalRowHost.current
    val haptics = host?.haptics ?: rememberHaptics()
    val blocked = stringResource(R.string.settings_locked)
    RowFrame(
        title, onClick = null, onLongClick = onLongClick, locked = locked, changed = changed, busy = busy,
        overline = overline, sub = sub, keyLine = keyLine, problem = problem, dense = dense,
        below = {
            Pills(options, selected, on = Visor.colors.control) { picked ->
                if (locked) {
                    haptics.tick(0.3f)
                    host?.notice?.show(blocked)
                } else if (picked != selected) {
                    haptics.toggle()
                    onPick(picked)
                }
            }
        },
    )
}

/** A value along a track: the number on the right, the slider under it; written when the finger lifts. */
@Composable
fun SliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    words: (Float) -> String,
    // False when the value was not taken, which puts the thumb back.
    onDone: (Float) -> Boolean,
    onLongClick: (() -> Unit)? = null,
    locked: Boolean = false,
    changed: Boolean = false,
    overline: String? = null,
    keyLine: String? = null,
    problem: String? = null,
    dense: Boolean = false,
    busy: Boolean = false,
) {
    var dragged by remember(value) { mutableFloatStateOf(value) }
    RowFrame(
        title, onClick = null, onLongClick = onLongClick, locked = locked, changed = changed, busy = busy,
        overline = overline, keyLine = keyLine, problem = problem, dense = dense,
        below = {
            Slider(
                value = dragged.coerceIn(range.start, range.endInclusive),
                onValueChange = { dragged = it },
                onValueChangeFinished = { if (!onDone(dragged)) dragged = value },
                valueRange = range,
                steps = steps,
                enabled = !locked,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Visor.colors.control,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                    disabledThumbColor = Visor.colors.textSecondary,
                    disabledActiveTrackColor = Visor.colors.textSecondary,
                    disabledInactiveTrackColor = Visor.colors.control,
                ),
            )
        },
    ) {
        Text(words(dragged), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 16.dp))
    }
}

/** A row that leads to a page, or with no [chevron] does something there and then; [onCard] when it sits inside [Rows]. */
@Composable
fun NavRow(icon: ImageVector?, title: String, summary: String?, onClick: () -> Unit, dim: Boolean = false, onCard: Boolean = false, enabled: Boolean = true, chevron: Boolean = true) {
    val colors = Visor.colors
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = if (onCard) 16.dp else SIDE, vertical = if (onCard) 12.dp else 11.dp).alpha(if (dim || !enabled) 0.45f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (onCard) colors.control else colors.raised), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = colors.textPrimary)
            }
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = Visor.type.body, color = colors.textPrimary)
            if (!summary.isNullOrEmpty()) Text(summary, style = Visor.type.label, color = colors.textSecondary, maxLines = lineLimit(1), overflow = TextOverflow.Ellipsis)
        }
        if (chevron) Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = colors.textTertiary)
    }
}

/** An outlined tile with a hint, where the next pin would go. */
@Composable
fun HintTile(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(CARD_RADIUS)).border(1.dp, Visor.colors.control, RoundedCornerShape(CARD_RADIUS)).padding(14.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(text, style = Visor.type.label, color = Visor.colors.textSecondary)
    }
}

/** A row for [Rows], where a lambda alone would read as a block: `if (x) row { ... } else null`. */
fun row(content: @Composable () -> Unit): @Composable () -> Unit = content
