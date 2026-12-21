package com.macedonga.visor.data.gallery

import android.content.Context
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.repository.media.PhoneShotRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class DefaultPhoneShotRepository @Inject constructor(@ApplicationContext private val context: Context, private val albums: DefaultAlbumRepository) : PhoneShotRepository {
    override suspend fun newest(): List<PhoneShot> = context.recentShots(albums)
}
