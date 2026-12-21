package com.macedonga.visor.di

import android.content.Context
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.storage.Stores
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Where the saved settings are opened: one [Stores] for the process, over the app's own files. */
@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    /** The Keystore key that seals [com.macedonga.visor.data.storage.Shelf.SECRETS]. A new name is every secret lost. */
    const val SETTINGS_KEY = "visor.settings"

    // The app's own injections own parts of it, so the files are read from the app's onCreate on.
    @Provides
    @Singleton
    fun stores(@ApplicationContext context: Context, scopes: CoroutineScopes): Stores = Stores(context.filesDir, KeystoreSealer(alias = SETTINGS_KEY), scopes)
}
