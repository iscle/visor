package com.macedonga.visor.presentation.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.ui.NavDisplay
import com.macedonga.visor.presentation.theme.SETTLE_EASE

/** Screens dissolve into one another: the outgoing one leaves first, the incoming settles in from a hair smaller. */
internal fun AnimatedContentTransitionScope<*>.dissolve(): ContentTransform =
    (fadeIn(tween(ENTER_MS, delayMillis = OVERLAP_MS, easing = SETTLE_EASE)) + scaleIn(tween(ENTER_MS, delayMillis = OVERLAP_MS, easing = SETTLE_EASE), initialScale = 0.96f))
        .togetherWith(fadeOut(tween(LEAVE_MS)) + scaleOut(tween(LEAVE_MS), targetScale = 1.02f))

/** Going back, the screen underneath is simply there: only the one being left dissolves, above it. */
internal fun AnimatedContentTransitionScope<*>.dissolveBack(): ContentTransform =
    (EnterTransition.None togetherWith fadeOut(tween(LEAVE_MS * 2, easing = SETTLE_EASE)) + scaleOut(tween(LEAVE_MS * 2, easing = SETTLE_EASE), targetScale = 0.97f))
        .apply { targetContentZIndex = -1f }

/** [dissolveBack] under a finger. */
internal fun AnimatedContentTransitionScope<*>.dissolveUnderFinger(): ContentTransform =
    (EnterTransition.None togetherWith fadeOut(tween(ENTER_MS)) + scaleOut(tween(ENTER_MS), targetScale = 0.9f))
        .apply { targetContentZIndex = -1f }

internal const val LIVE_FADE_MS = 260
internal const val SETTINGS_FADE_MS = 220
private const val ENTER_MS = 420
private const val LEAVE_MS = 180
private const val OVERLAP_MS = 90

/** Screens the pair travels to on the one stage only cross-fade, both ways. */
internal fun EntryProviderScope<*>.crossFade(ms: Int) =
    NavDisplay.transitionSpec { fadeIn(tween(ms)) togetherWith fadeOut(tween(ms)) } +
        NavDisplay.popTransitionSpec { (EnterTransition.None togetherWith fadeOut(tween(ms))).apply { targetContentZIndex = -1f } } +
        NavDisplay.predictivePopTransitionSpec { (EnterTransition.None togetherWith fadeOut(tween(ms))).apply { targetContentZIndex = -1f } }
