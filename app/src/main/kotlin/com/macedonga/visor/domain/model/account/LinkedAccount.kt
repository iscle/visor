package com.macedonga.visor.domain.model.account

/** A provider account of the Meta account: its svc89 account type, the Graph name and the app id its token is minted for. */
enum class LinkedAccountType(val wire: Int, val graphName: String, val appId: String) {
    FACEBOOK(1, "FACEBOOK", "1053491986377452"),
    INSTAGRAM(2, "INSTAGRAM", "1313693057438013"),
    THREADS(3, "THREADS", "1590413528774085"),
}

/** A linked account as the Meta account lists it: the id the Graph queries take, its name, and whether glasses may use it. */
class LinkedAccountRef(val type: LinkedAccountType, val obfuscatedId: String, val name: String, val forGlasses: Boolean)

/** A linked account's access token and, when Meta gives one, its first-party token. Secrets: never log them. */
class LinkedTokens(val accessToken: String, val firstPartyToken: String?)
