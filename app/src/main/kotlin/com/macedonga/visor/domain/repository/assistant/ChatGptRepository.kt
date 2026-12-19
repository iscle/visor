package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import kotlinx.coroutines.flow.StateFlow

/** The sign-in to a ChatGPT plan. */
interface ChatGptRepository {
    val signIn: StateFlow<ChatGptSignIn>

    /**
     * ChatGPT answered that it does not share the plan with Visor (subscription_sharing_user_not_eligible): in #103 the
     * app's usage setting in ChatGPT, switched off and on again, made it share. OpenAI asks apps to say so, not to sign
     * in again; the sign-in and its registration stay, since the usage setting belongs to the registration.
     */
    val notShared: StateFlow<Boolean>

    /** The plan's limit, or this app's, was reached; it clears with the next answer that goes through. */
    val limited: StateFlow<Boolean>

    /** The person has seen once that answers now use their plan. */
    val noteShown: StateFlow<Boolean>
    fun noteSeen()

    /**
     * Starts a sign-in: the listener first, then [ChatGptSignIn.Waiting] with the page to open. A code the token endpoint
     * refuses is dropped and the page asked once more, now with the app id the first pass registered, as OpenAI's
     * guide says to.
     */
    fun start()

    /**
     * Back in Visor while the page was still waiting: the person left it, so nothing waits on screen. The listener
     * stays, so a sign-in finished in the browser after all still counts.
     */
    fun leftBrowser()
    fun pageOpened(url: String)

    /** Stops a sign-in in progress, or clears how the last one went. */
    fun cancel()

    /** Forgets the tokens; the app's registration stays, so signing in again is one consent. */
    fun signOut()
}
