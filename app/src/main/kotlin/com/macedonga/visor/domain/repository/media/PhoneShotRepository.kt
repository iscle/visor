package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.PhoneShot

/** The shots already on the phone. */
interface PhoneShotRepository {
    /** The newest shots in the photos and videos albums, newest first. */
    suspend fun newest(): List<PhoneShot>
}
