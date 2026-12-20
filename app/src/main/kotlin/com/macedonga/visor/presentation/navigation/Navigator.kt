package com.macedonga.visor.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import com.macedonga.visor.presentation.home.HomeReturn

/** Moves between the screens. The home is always at the bottom of [backStack]. */
@Stable
class Navigator(val backStack: NavBackStack<NavKey>) {
    /** What the home reads when it is back in front. */
    val homeReturn = HomeReturn()

    val current: NavKey? get() = backStack.lastOrNull()

    fun open(key: NavKey) {
        if (key == LiveKey) homeReturn.toTop = true
        backStack.add(key)
    }

    /** [open], unless [key] is in front already. */
    fun show(key: NavKey) {
        if (current != key) open(key)
    }

    // Keeps the last screen: a second tap on back during the pop fade must not empty the stack.
    fun back() {
        if (backStack.size > 1) backStack.removeLastOrNull()
    }

    /** Leaves [key] if it is still in front. */
    fun leave(key: NavKey) {
        if (current == key) backStack.removeLastOrNull()
        keepHome()
    }

    /** The home, with nothing above it. */
    fun home() {
        backStack.retainAll { it == HomeKey }
        keepHome()
    }

    private fun keepHome() {
        if (backStack.isEmpty()) backStack.add(HomeKey)
    }
}

/** A [Navigator] that opens with [start]; the screens open are kept when Android ends the process. */
@Composable
fun rememberNavigator(start: () -> List<NavKey>): Navigator {
    val backStack = rememberNavBackStack(*remember { start().toTypedArray() })
    return remember(backStack) { Navigator(backStack) }
}
