package com.macedonga.visor.data.setup

import android.content.Context
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

class FirstRun @Inject constructor(@ApplicationContext private val context: Context) : FirstRunRepository {
    override val pending: Boolean
        get() = !context.getSharedPreferences(ONBOARDING, Context.MODE_PRIVATE).getBoolean(DONE, false) &&
            File(context.filesDir, IdentityStore.DIRECTORY).list().isNullOrEmpty()

    override fun done() {
        context.getSharedPreferences(ONBOARDING, Context.MODE_PRIVATE).edit().putBoolean(DONE, true).apply()
    }

    private companion object {
        const val ONBOARDING = "onboarding"
        const val DONE = "done"
    }
}
