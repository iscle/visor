package com.macedonga.visor.entry

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.kit.protocol.KitProtocol
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.presentation.kit.KitConsentSheet
import com.macedonga.visor.presentation.kit.known
import com.macedonga.visor.presentation.theme.VisorTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The VDK's consent screen, over the app that asked: the scopes it wants and does not hold yet, Allow, Only this time
 * (until the app's last connection to Visor closes, as DAT's Allow once) or Don't allow.
 * The result is every scope the app holds afterwards, also when the person just goes back.
 */
@AndroidEntryPoint
class KitConsentActivity : ComponentActivity() {
    @Inject lateinit var grants: DefaultKitGrantRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only an app that started this for a result is named; Visor must see it to tie the grant to its certificate.
        val app = callingPackage?.takeIf { grants.certificateOf(it) != null }
        if (app == null) {
            setResult(RESULT_CANCELED)
            return finish()
        }
        answer(app)
        // A scope this Visor does not know cannot be granted: the result shows the app does not hold it.
        val asked = intent.getStringArrayExtra(KitProtocol.EXTRA_SCOPES).orEmpty().map(::Scope).filter { it in Scope.known }
        val missing = asked.toSet() - grants.scopesOf(app)
        if (missing.isEmpty()) return finish()

        enableEdgeToEdge()
        val label = grants.labelOf(app)
        setContent {
            VisorTheme {
                KitConsentSheet(
                    label, missing,
                    onOnce = {
                        grants.allowOnce(app, missing)
                        answer(app)
                        finish()
                    },
                    onAllow = {
                        grants.set(app, grants.scopesOf(app) + missing)
                        answer(app)
                        finish()
                    },
                    onDeny = ::finish,
                )
            }
        }
    }

    private fun answer(app: String) {
        val held = grants.scopesOf(app).map { it.id }.toTypedArray()
        setResult(RESULT_OK, Intent().putExtra(KitProtocol.EXTRA_SCOPES, held))
    }
}
