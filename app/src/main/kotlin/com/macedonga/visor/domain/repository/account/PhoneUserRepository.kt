package com.macedonga.visor.domain.repository.account

/** Whose phone this is. */
interface PhoneUserRepository {
    /** The phone owner's own contact card, first word of the name; null without one or without the permission. */
    suspend fun firstName(): String?
}
