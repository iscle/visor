package com.macedonga.visor.entry

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.macedonga.visor.data.toolkit.Toolkit
import com.macedonga.visor.domain.model.settings.ToolkitProgress
import com.macedonga.visor.presentation.theme.VisorTheme
import com.macedonga.visor.presentation.toolkit.ToolkitSheet
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Shows the toolkit setup: [ToolkitSheet] over whatever asked for it. */
@AndroidEntryPoint
class ToolkitActivity : ComponentActivity() {
    @Inject lateinit var toolkit: Toolkit

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VisorTheme {
                ToolkitSheet(toolkit.progress, onAllow = { toolkit.answer(true) }, onLeave = ::leave)
            }
        }
    }

    // Going away while asked is a no; going away while the setup runs leaves it running, in its notification.
    private fun leave() {
        if (toolkit.progress.value is ToolkitProgress.Asking) toolkit.answer(false)
        toolkit.dismiss()
        finish()
    }
}
