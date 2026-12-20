package com.macedonga.visor.domain.model.media

import com.macedonga.visor.R

/** When the glasses' new photos and videos come over on their own. */
enum class AutoImport(val title: Int) {
    CHARGING(R.string.import_charging),
    ALWAYS(R.string.import_always),
    OFF(R.string.import_off),
}
