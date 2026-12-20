package com.macedonga.visor.presentation.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.unit.dp

/** The app's one settling curve: the pair's handover, screens, pages and pills. */
internal val SETTLE_EASE = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** The rounded top corners of a sheet that slides up under a stage. */
val SHEET_RADIUS = 28.dp
