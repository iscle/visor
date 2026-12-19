package com.macedonga.visor.domain.repository.account

import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LinkedAccountRef
import com.macedonga.visor.domain.model.account.LinkedAccountType

/** Links the Meta and provider accounts the glasses' apps use. */
interface AccountLinkRepository {
    /** Whether the glasses hold a Meta account; null when they do not answer. */
    suspend fun metaPresent(): Boolean?

    /** Mints the user's token for the accounts app and sends the Meta account to the glasses. */
    suspend fun syncMeta(): LinkOutcome

    /** The provider accounts linked to the user's Meta account, as Meta lists them; null when they cannot be read. */
    suspend fun linkedAccounts(): List<LinkedAccountRef>?

    /** Sends a provider account to the glasses: with its ids they set it up from the tokens, without them they look it up. */
    suspend fun syncLinked(type: LinkedAccountType): LinkOutcome
}
