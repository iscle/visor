package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import android.provider.ContactsContract
import com.macedonga.visor.util.allows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phone owner's own contact card, first word of the name; null without one or without the permission. */
suspend fun ownerFirstName(context: Context): String? = withContext(Dispatchers.IO) {
    if (!context.allows(Manifest.permission.READ_CONTACTS)) return@withContext null
    runCatching {
        context.contentResolver.query(
            ContactsContract.Profile.CONTENT_URI, arrayOf(ContactsContract.Profile.DISPLAY_NAME_PRIMARY), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() } else null }
    }.getOrNull()
}
