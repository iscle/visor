package com.macedonga.visor.data.display

import android.content.Context
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.repository.display.CaptionsChoiceRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class CaptionsChoices @Inject constructor(@ApplicationContext context: Context) : CaptionsChoiceRepository {
    private val prefs = context.getSharedPreferences("captions", Context.MODE_PRIVATE)
    private val _choice = MutableStateFlow(
        CaptionsChoice(
            runCatching { CaptionsMode.valueOf(prefs.getString(MODE, null).orEmpty()) }.getOrDefault(CaptionsMode.CAPTIONS),
            prefs.getString(SELF, null) ?: "en",
            prefs.getString(OTHER, null) ?: "es",
        ),
    )
    override val choice: StateFlow<CaptionsChoice> = _choice.asStateFlow()

    override fun choose(choice: CaptionsChoice) {
        _choice.value = choice
        prefs.edit().putString(MODE, choice.mode.name).putString(SELF, choice.self).putString(OTHER, choice.other).apply()
    }

    private companion object {
        const val MODE = "mode"
        const val SELF = "self"
        const val OTHER = "other"
    }
}
