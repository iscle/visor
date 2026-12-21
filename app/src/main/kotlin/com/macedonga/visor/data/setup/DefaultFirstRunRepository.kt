package com.macedonga.visor.data.setup

import android.content.Context
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultFirstRunRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    stores: Stores
) : FirstRunRepository {
    private val finished = stores.part(Shelf.SETTINGS, "onboarding_done", false)

    override val pending: Boolean
        get() = !finished.value && File(context.filesDir, DefaultOwnedPairsRepository.DIRECTORY).list()
            .isNullOrEmpty()

    override fun done() = finished.update { true }
}
