package com.macedonga.visor.presentation.navigation

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class NavViewModel @Inject constructor(private val setup: FirstRunRepository, private val control: ConnectionControl) : ViewModel() {
    val firstRun: Boolean get() = setup.pending

    /** The setup was finished or closed: the app opens on the home from now on. */
    fun onboarded() = setup.done()

    fun connect(target: GlassesTarget) = control.start(target)
}
