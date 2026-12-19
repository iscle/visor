package com.macedonga.visor.data.webapps

import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.identity.appstore.fetchAppCatalogue
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.repository.apps.AppCatalogueRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AppCatalogue @Inject constructor(private val login: MetaLogin) : AppCatalogueRepository {
    override suspend fun fetch(serial: String, release: String): List<CatalogueApp> =
        withContext(Dispatchers.IO) { fetchAppCatalogue(login.source.get(), serial, release) }
}
