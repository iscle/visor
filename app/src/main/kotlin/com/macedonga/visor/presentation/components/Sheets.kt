package com.macedonga.visor.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.settings.same
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.asHeading
import com.macedonga.visor.presentation.theme.SHEET_RADIUS
import com.macedonga.visor.presentation.theme.Visor

/** The bottom sheet every settings page uses. It opens whole, so its answers at the foot are in view. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisorSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    VisorSheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true), content)

/** The same sheet with its [state] in the caller's hands, to slide it away before it goes. */
@ExperimentalMaterial3Api
@Composable
fun VisorSheet(onDismiss: () -> Unit, state: SheetState, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Visor.colors.surface,
        shape = RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(50)).background(Visor.colors.control)) },
    ) {
        CompositionLocalProvider(LocalOnSheet provides true) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = 20.dp), content = content)
        }
    }
}

/** The part of a sheet that can outgrow the screen: it scrolls, and what comes after it stays in view. */
@Composable
fun ColumnScope.SheetBody(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)

@Composable
fun SheetTitle(title: String, sub: String? = null) {
    Column(Modifier.padding(horizontal = SIDE).padding(top = 6.dp, bottom = 16.dp)) {
        Text(title, style = Visor.type.heading, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
        if (sub != null) Text(sub, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
    }
}

/** A question, its answer and Cancel; the answer closes the sheet, then acts. */
@Composable
fun ConfirmSheet(title: String, text: String?, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismiss: String = stringResource(R.string.cancel)) {
    VisorSheet(onDismiss) {
        SheetBody { SheetTitle(title, text) }
        SheetAnswers(confirm, {
            onDismiss()
            onConfirm()
        }, dismiss, onDismiss)
    }
}

/** A sheet's two answers across its foot, in reach of a thumb: the way back on the left, the answer on the right. */
@Composable
fun SheetAnswers(answer: String, onAnswer: () -> Unit, back: String, onBack: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WidePill(back, onBack, Modifier.weight(1f), quiet = true)
        WidePill(answer, onAnswer, Modifier.weight(1f), enabled = enabled)
    }
}

/** A list of options, the chosen one checked; picking one closes the sheet. A filter field once the list is long. */
@Composable
fun <T> ChoiceSheet(
    title: String,
    options: List<Triple<T, String, String?>>,
    selected: T?,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    sub: String? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    VisorSheet(onDismiss) {
        SheetTitle(title, sub)
        if (options.size > 12) {
            SearchField(query, { query = it }, stringResource(R.string.settings_filter), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
        val needle = query.trim().lowercase()
        val shown = if (needle.isEmpty()) options else options.filter { needle in it.second.lowercase() || needle in (it.third ?: "").lowercase() }
        if (shown.isEmpty()) Text(stringResource(R.string.nothing_found), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = SIDE, vertical = 14.dp))
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
            items(shown.size) { i ->
                val (value, label, detail) = shown[i]
                Row(
                    Modifier.fillMaxWidth().semantics { this.selected = value == selected }.clickable {
                        onPick(value)
                        onDismiss()
                    }.padding(horizontal = SIDE, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = Visor.type.body, color = Visor.colors.textPrimary)
                        if (detail != null) Text(detail, style = Visor.type.label, color = Visor.colors.textSecondary)
                    }
                    if (value == selected) Icon(VisorIcons.Check, null, Modifier.padding(start = 12.dp).size(22.dp), tint = Color.White)
                }
            }
        }
    }
}

/** A sheet's text field: a rounded well with the hint inside while it is empty; [focus] takes the keyboard at once. */
@Composable
fun SheetField(
    value: String,
    onValue: (String) -> Unit,
    hint: String = "",
    singleLine: Boolean = true,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    focus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Box(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Visor.colors.raised)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (value.isEmpty()) Text(hint, style = Visor.type.body, color = Visor.colors.textTertiary)
        BasicTextField(
            value = value,
            onValueChange = onValue,
            singleLine = singleLine,
            textStyle = Visor.type.body.copy(color = Visor.colors.textPrimary),
            cursorBrush = SolidColor(Color.White),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth().heightIn(min = if (singleLine) 0.dp else 140.dp).focusRequester(focusRequester),
        )
    }
}

/** Text to write: one field, and Save; [extra] sits beside Save, such as Paste. */
@Composable
fun TextSheet(
    title: String,
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    sub: String? = null,
    hint: String = "",
    singleLine: Boolean = true,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    valid: (String) -> Boolean = { true },
    filter: (String) -> String = { it },
    extra: (@Composable RowScope.(set: (String) -> Unit) -> Unit)? = null,
) {
    var draft by remember { mutableStateOf(initial) }
    VisorSheet(onDismiss) {
        SheetTitle(title, sub)
        // Long text scrolls inside the field; Save stays below it.
        SheetField(
            draft, { draft = filter(it) }, hint = hint, singleLine = singleLine, secret = secret, keyboard = keyboard, focus = true,
            modifier = Modifier.weight(1f, fill = false),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            extra?.invoke(this) { draft = it }
            Spacer(Modifier.weight(1f))
            ActionPill(stringResource(R.string.settings_save), {
                onSave(draft)
                onDismiss()
            }, enabled = valid(draft) && draft != initial)
        }
    }
}

/** The search field: a pill with a glass in it. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Visor.colors.raised).heightIn(min = 46.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VisorIcons.Search, null, Modifier.size(18.dp), tint = Visor.colors.textSecondary)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(hint, style = Visor.type.body, color = Visor.colors.textSecondary)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = Visor.type.body.copy(color = Visor.colors.textPrimary),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { onQuery("") }, contentAlignment = Alignment.Center) {
                Icon(VisorIcons.Close, stringResource(R.string.settings_clear), Modifier.size(18.dp), tint = Visor.colors.textSecondary)
            }
        }
    }
}

/** A secret as its last four characters; null when there is none. */
internal fun masked(secret: String): String? = secret.takeIf { it.isNotBlank() }?.let { "••••" + it.takeLast(4) }

internal fun isWebAddress(text: String): Boolean = text.trim().let { it.startsWith("https://") || it.startsWith("http://") }
