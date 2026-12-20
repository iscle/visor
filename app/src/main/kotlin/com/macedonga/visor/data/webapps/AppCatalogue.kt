package com.macedonga.visor.data.webapps

import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.repository.apps.AppCatalogueRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

class AppCatalogue @Inject constructor(private val login: MetaLogin) : AppCatalogueRepository {
    override suspend fun fetch(serial: String, release: String): List<CatalogueApp> =
        withContext(Dispatchers.IO) { fetchAppCatalogue(login.source.get(), serial, release) }
}
