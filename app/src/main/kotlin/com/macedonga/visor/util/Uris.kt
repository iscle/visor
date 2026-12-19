package com.macedonga.visor.util

import android.net.Uri
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.domain.model.media.PhoneShot

val PhoneItem.contentUri: Uri get() = Uri.parse(uri)

val PhoneShot.contentUri: Uri get() = Uri.parse(uri)
