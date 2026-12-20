package com.macedonga.visor.data.gallery

import android.content.Context
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.repository.media.PhoneShotRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class RecentShots @Inject constructor(@ApplicationContext private val context: Context, private val albums: Albums) : PhoneShotRepository {
    override suspend fun newest(): List<PhoneShot> = recentShots(context, albums)
}
