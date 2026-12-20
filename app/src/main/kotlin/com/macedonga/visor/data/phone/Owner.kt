package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import android.provider.ContactsContract
import com.macedonga.visor.domain.repository.account.OwnerRepository
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

class Owner @Inject constructor(@ApplicationContext private val context: Context) :
    OwnerRepository {
    override suspend fun firstName(): String? = withContext(Dispatchers.IO) {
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
