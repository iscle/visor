package com.macedonga.visor.presentation.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.asHeading
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.components.WidePill
import com.macedonga.visor.presentation.theme.Visor
import kotlinx.coroutines.launch

/** The ask: a star and three answers. Swiping it away counts as Later. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StarSheet(onOk: () -> Unit, onLater: () -> Unit, onNever: () -> Unit) {
    val colors = Visor.colors
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    // The sheet slides away before the answer takes it out.
    fun answer(then: () -> Unit) {
        scope.launch { state.hide() }.invokeOnCompletion { then() }
    }
    VisorSheet(onLater, state = state) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = SIDE),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .padding(bottom = 16.dp)
                    .size(68.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.raised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(VisorIcons.Star, null, Modifier.size(32.dp), tint = colors.textPrimary)
            }
            Text(
                stringResource(R.string.star_title),
                style = Visor.type.title,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = 28.dp)
                    .asHeading(),
            )
            WidePill(stringResource(R.string.star_ok), { answer(onOk) }, Modifier.fillMaxWidth())
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                WidePill(
                    stringResource(R.string.star_never),
                    { answer(onNever) },
                    Modifier.weight(1f),
                    quiet = true
                )
                WidePill(
                    stringResource(R.string.star_no),
                    { answer(onLater) },
                    Modifier.weight(1f),
                    quiet = true
                )
            }
        }
    }
}
