package com.macedonga.visor.domain.repository.account

/** The Spotify keys the person entered. */
interface SpotifyRepository {
    var clientId: String
    var clientSecret: String
}
