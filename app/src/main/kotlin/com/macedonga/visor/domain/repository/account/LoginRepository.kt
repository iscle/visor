package com.macedonga.visor.domain.repository.account

import com.macedonga.visor.domain.login.bloks.BloksHost
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import com.macedonga.visor.domain.model.account.LoginStatus
import kotlinx.coroutines.flow.StateFlow

/** The Meta login. */
interface LoginRepository {
    val status: StateFlow<LoginStatus>

    /** The request the login page is showing, or null when no login is under way. */
    val pending: AuthorizeRequest?

    /** Reads the sealed login off the main thread; a login under way is left as it is. */
    fun refresh()
    fun begin(): AuthorizeRequest

    /** Every Bloks call of the last native login, or null when there was none. */
    fun trace(): String?

    /** A native login session (Meta's Bloks screens) for the request [begin] made. */
    fun nativeSession(darkMode: Boolean, host: BloksHost): BloksSession

    /** How the native login ended: a code is exchanged for the FRLA, a token is the FRLA. */
    fun finishNative(outcome: BloksSession.Outcome)

    /** Forget the cached login. */
    fun logOut()
}
