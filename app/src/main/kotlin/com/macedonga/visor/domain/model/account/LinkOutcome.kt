package com.macedonga.visor.domain.model.account

/** What a link attempt came to, for the Accounts page to say. */
enum class LinkOutcome { LINKED, LOGGED_OUT, UNREACHABLE, NO_ANSWER, REFUSED, META_REFUSED, NOT_LINKED, NEEDS_INTERNET }
