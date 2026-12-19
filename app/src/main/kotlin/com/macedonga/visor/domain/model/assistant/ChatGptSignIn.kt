package com.macedonga.visor.domain.model.assistant

/** Where a sign-in stands. [Waiting.url] is the page to open in the browser. */
sealed interface ChatGptSignIn {
    data object Idle : ChatGptSignIn
    data class Waiting(val url: String) : ChatGptSignIn
    data object Finishing : ChatGptSignIn
    data class Failed(val why: ChatGptRefusal, val words: String = "") : ChatGptSignIn
}

enum class ChatGptRefusal { DECLINED, NOT_ELIGIBLE, EXPIRED, OTHER }
