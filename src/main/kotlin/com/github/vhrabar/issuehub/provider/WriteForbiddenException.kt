package com.github.vhrabar.issuehub.provider

/**
 * The tracker refused a write because of what the token may do, not because of what was sent.
 *
 * Kept apart from other refusals, such as a locked issue, because no write to that repository will
 * work until the token changes: [IssueWriter.canWrite] answers [WriteAccess.DENIED] from then on.
 */
class WriteForbiddenException(
    message: String,
    /** Where the user can change what the token may do. */
    @Suppress("unused")
    val tokenPageUrl: String,
    cause: Throwable? = null,
) : Exception(message, cause)
