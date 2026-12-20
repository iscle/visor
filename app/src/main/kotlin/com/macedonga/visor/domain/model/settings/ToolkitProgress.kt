@file:OptIn(KitInternal::class)

package com.macedonga.visor.domain.model.settings

import com.macedonga.visor.R
import com.macedonga.visor.kit.protocol.KitInternal

/** The steps of setting a pair up for Meta's toolkit, in order. */
enum class ToolkitStep(val text: Int) {
    KEY(R.string.toolkit_step_key),
    APP(R.string.toolkit_step_app),
    MANIFEST(R.string.toolkit_step_manifest),
    PERMISSIONS(R.string.toolkit_step_permissions),
}

/** Where the setup is, for its screen and its notification. */
sealed interface ToolkitProgress {
    data object Idle : ToolkitProgress

    /** Waiting for the person to allow the setup that [app] needs. */
    data class Asking(val app: String) : ToolkitProgress

    /** At [step]; [fraction] while the toolkit app downloads. */
    data class Running(val step: ToolkitStep, val fraction: Float? = null) : ToolkitProgress
    data object Ready : ToolkitProgress
    data class Failed(val step: ToolkitStep?, val reason: String) : ToolkitProgress
}
