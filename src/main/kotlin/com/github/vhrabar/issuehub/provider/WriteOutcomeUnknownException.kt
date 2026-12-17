package com.github.vhrabar.issuehub.provider

/**
 * A write was sent, but the tracker never confirmed it, so it may or may not have been applied.
 *
 * Kept apart from [NetworkUnavailableException], where nothing was changed and trying again is
 * safe: repeating this write could post a comment or file an issue twice.
 */
class WriteOutcomeUnknownException(
    /** The host that didn't confirm, for the message; null when the request had none. */
    val server: String?,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
