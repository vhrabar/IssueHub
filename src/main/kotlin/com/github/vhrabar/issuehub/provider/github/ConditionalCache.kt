package com.github.vhrabar.issuehub.provider.github

import java.net.URI
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * The last successful answer to each GET, kept so the next identical GET can ask GitHub "changed
 * since this `ETag`?" instead of downloading it again.
 *
 * GitHub answers an unchanged resource with `304 Not Modified`, which doesn't count against the rate
 * limit for an authenticated request, and the stored response stands in for it.
 *
 * Entries are keyed by the token as well as the address, so one account is never handed what
 * another was allowed to read. Only a digest of the token is kept in the key. Held in memory only,
 * like the tool window's own snapshot, and bounded: the least recently used entry goes first.
 */
internal class ConditionalCache(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    internal data class Key(
        val uri: URI,
        val accept: String,
        val tokenDigest: String,
    )

    private val entries =
        object : LinkedHashMap<Key, HttpResponse<String>>(capacity, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, HttpResponse<String>>) = size > capacity
        }

    /** The stored response for [key], when it carries an `ETag` to ask with. */
    @Synchronized
    fun get(key: Key): HttpResponse<String>? = entries[key]

    /** Keeps [response] for [key] when GitHub tagged it; an untagged answer replaces nothing useful, so it drops the entry. */
    @Synchronized
    fun store(
        key: Key,
        response: HttpResponse<String>,
    ) {
        if (etagOf(response) != null) entries[key] = response else entries.remove(key)
    }

    @Synchronized
    fun remove(key: Key) {
        entries.remove(key)
    }

    /** Drops every entry whose key matches, whichever account it was read with. */
    @Synchronized
    fun removeIf(predicate: (Key) -> Boolean) {
        entries.keys.removeIf(predicate)
    }

    @get:Synchronized
    val size: Int get() = entries.size

    companion object {
        const val DEFAULT_CAPACITY = 64
        private const val LOAD_FACTOR = 0.75f
        private const val ANONYMOUS = "anonymous"

        fun key(
            uri: URI,
            accept: String,
            token: String?,
        ): Key = Key(uri, accept, digest(token))

        fun etagOf(response: HttpResponse<String>): String? =
            response
                .headers()
                .firstValue(ETAG_HEADER)
                .orElse(null)
                ?.takeIf { it.isNotBlank() }

        private fun digest(token: String?): String {
            if (token.isNullOrBlank()) return ANONYMOUS
            val bytes = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        const val ETAG_HEADER = "ETag"
        const val IF_NONE_MATCH_HEADER = "If-None-Match"
    }
}
