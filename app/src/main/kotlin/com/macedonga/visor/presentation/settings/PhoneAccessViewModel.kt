package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.repository.account.SpotifyRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class PhoneAccessViewModel @Inject constructor(private val connection: GlassesRepository, private val spotify: SpotifyRepository) : ViewModel() {
    var clientId: String
        get() = spotify.clientId
        set(value) {
            spotify.clientId = value
        }
    var clientSecret: String
        get() = spotify.clientSecret
        set(value) {
            spotify.clientSecret = value
        }

    /** The glasses' Bluetooth address, once they are claimed. */
    fun address(): String? = (connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address
}
