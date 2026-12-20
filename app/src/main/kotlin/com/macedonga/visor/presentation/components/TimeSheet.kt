package com.macedonga.visor.presentation.components

import android.text.format.DateFormat
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R

/** A clock to pick a time of day on, starting at [minute] of the day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeSheet(minute: Int, onSet: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(minute / 60 % 24, minute % 60, is24Hour = DateFormat.is24HourFormat(LocalContext.current))
    VisorSheet(onDismiss) {
        SheetBody { TimePicker(state, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp)) }
        SheetAnswers(stringResource(R.string.adv_set), {
            onDismiss()
            onSet(state.hour * 60 + state.minute)
        }, stringResource(R.string.cancel), onDismiss)
    }
}
