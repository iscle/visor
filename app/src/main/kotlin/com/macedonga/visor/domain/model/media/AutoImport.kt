package com.macedonga.visor.domain.model.media

import com.macedonga.visor.R

/** When the glasses' new photos and videos come over on their own. */
enum class AutoImport { CHARGING, ALWAYS, OFF }

internal val AutoImport.title: Int
    get() = when (this) {
        AutoImport.CHARGING -> R.string.import_charging
        AutoImport.ALWAYS -> R.string.import_always
        AutoImport.OFF -> R.string.import_off
    }
