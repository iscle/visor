package com.macedonga.visor.data.display

import android.content.Context
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.repository.display.PrompterScriptRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The one script and how it shows, kept on the phone. */
@Singleton
class PrompterScript @Inject constructor(@ApplicationContext context: Context) : PrompterScriptRepository {
    private val prefs = context.getSharedPreferences("teleprompter", Context.MODE_PRIVATE)
    private val _text = MutableStateFlow(prefs.getString(TEXT, "").orEmpty())
    override val text: StateFlow<String> = _text.asStateFlow()
    private val _look = MutableStateFlow(
        PrompterLook().let { d ->
            PrompterLook(
                sizeSp = prefs.getFloat(SIZE, d.sizeSp.toFloat()).toDouble(),
                speed = prefs.getFloat(SPEED, d.speed.toFloat()).toDouble(),
                paged = prefs.getBoolean(PAGED, d.paged),
            )
        },
    )
    override val look: StateFlow<PrompterLook> = _look.asStateFlow()

    override fun setText(text: String) {
        _text.value = text
        prefs.edit().putString(TEXT, text).apply()
    }

    override fun setLook(look: PrompterLook) {
        _look.value = look
        prefs.edit().putFloat(SIZE, look.sizeSp.toFloat()).putFloat(SPEED, look.speed.toFloat())
            .putBoolean(PAGED, look.paged).apply()
    }

    private companion object {
        const val TEXT = "text"
        const val SIZE = "size"
        const val SPEED = "speed"
        const val PAGED = "paged"
    }
}
