package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import android.provider.ContactsContract
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.repository.account.PhoneUserRepository
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class DefaultPhoneUserRepository @Inject constructor(@ApplicationContext private val context: Context, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) :
    PhoneUserRepository {
    override suspend fun firstName(): String? = withContext(ioDispatcher) {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return@withContext null
        runCatching {
            context.contentResolver.query(
                ContactsContract.Profile.CONTENT_URI,
                arrayOf(ContactsContract.Profile.DISPLAY_NAME_PRIMARY),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.trim()?.substringBefore(' ')
                    ?.takeIf { it.isNotEmpty() } else null
            }
        }.getOrNull()
    }
}
