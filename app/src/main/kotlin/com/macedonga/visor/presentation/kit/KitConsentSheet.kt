package com.macedonga.visor.presentation.kit

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.presentation.settings.components.SIDE
import com.macedonga.visor.presentation.settings.components.SheetAnswers
import com.macedonga.visor.presentation.settings.components.SheetBody
import com.macedonga.visor.presentation.settings.components.SheetTitle
import com.macedonga.visor.presentation.settings.components.VisorSheet
import com.macedonga.visor.presentation.settings.components.WidePill
import com.macedonga.visor.presentation.theme.Visor

/** What [label] wants and does not hold yet, and the person's answer. */
@Composable
fun KitConsentSheet(label: String, missing: Set<Scope>, onOnce: () -> Unit, onAllow: () -> Unit, onDeny: () -> Unit) {
    VisorSheet(onDismiss = onDeny) {
        SheetTitle(stringResource(R.string.kit_consent_title, label))
        SheetBody {
            for (scope in KitScopes.KNOWN.filter { it in missing }) {
                Text(
                    stringResource(KitScopes.TEXT.getValue(scope)),
                    style = Visor.type.body,
                    color = Visor.colors.textPrimary,
                    modifier = Modifier.padding(horizontal = SIDE).padding(bottom = 12.dp),
                )
            }
        }
        WidePill(
            stringResource(R.string.kit_consent_once),
            onOnce,
            Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 8.dp),
            quiet = true,
        )
        SheetAnswers(
            stringResource(R.string.kit_consent_allow),
            onAllow,
            stringResource(R.string.kit_consent_deny),
            onDeny,
        )
    }
}
