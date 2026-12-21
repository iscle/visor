package com.macedonga.visor.data.identity.token

/** What the token exchange answers for the Meta account. The access token is a secret: never log it. */
class AccountIdentity(
    val accessToken: String,
    val userId: String,
    val appId: String,
    val accountId: String,
    val name: String,
    val profilePictureUrl: String,
    val isEmployee: Boolean,
    val isTestUser: Boolean,
    val analyticsClaim: String,
)
