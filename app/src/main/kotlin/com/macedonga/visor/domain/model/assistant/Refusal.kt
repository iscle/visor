package com.macedonga.visor.domain.model.assistant

/** What the person can do about a provider refusing an answer. */
enum class Refusal {
    /** The key is wrong or revoked: paste it again, or make another. */
    KEY,

    /** The account has no credit left: add some. */
    CREDIT,

    /** Too many requests, or the quota for now is used up: wait, or raise the limit. */
    LIMIT,

    /** The key cannot use this model: pick another. */
    MODEL,

    /** ChatGPT does not share the person's plan with Visor: allow it in ChatGPT's usage settings. */
    PLAN,
}

/**
 * A provider refused an answer: its status and words as it gave them, and [why] when Visor knows what the person can
 * do about it. The message keeps the "the model answered" form other checks read.
 */
class ModelRefused(val code: Int, val detail: String, val why: Refusal?) : IllegalStateException("the model answered $code: $detail")
