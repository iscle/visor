package com.macedonga.visor.domain.model.settings

import androidx.annotation.StringRes

/** Where an install is. [done] and [total] are bytes for the download and the transfer. */
sealed interface LanguageWork {
    data object Idle : LanguageWork
    data class Working(val language: GlassesLanguage, val step: Step, val done: Long = 0, val total: Long = 0) : LanguageWork
    data class Finished(val language: GlassesLanguage, val recognitionChecked: Boolean = true) : LanguageWork
    /** [words] say why on the screen when the failure is one the screen knows, else the English [why]. */
    data class Failed(val language: GlassesLanguage, @StringRes val words: Int? = null, val args: List<Any> = emptyList(), val why: String = "") : LanguageWork

    enum class Step { CHECKING_PHONE, ASKING, DOWNLOADING, SENDING, SWITCHING }
}

/** A failure with its English [message] for the log and its [words] for the screen. */
class LanguageError(message: String, @StringRes val words: Int, vararg val args: Any) : IllegalStateException(message)
