package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.model.AssigneeFilter
import com.github.vhrabar.issuehub.model.IssueCloseReason
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueSortDirection
import com.github.vhrabar.issuehub.model.IssueSortField
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueStateFilter
import com.github.vhrabar.issuehub.model.MilestoneChange
import com.github.vhrabar.issuehub.model.MilestoneFilter
import com.github.vhrabar.issuehub.provider.NetworkUnavailableException
import com.github.vhrabar.issuehub.provider.WriteOutcomeUnknownException
import com.intellij.openapi.diagnostic.thisLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLHandshakeException
import kotlin.collections.filterNot
import kotlin.time.Duration.Companion.seconds

class GitHubApiException(
    message: String,
    /** The HTTP status GitHub answered with; null when the request never got that far. */
    val status: Int? = null,
    /** When GitHub will answer again; set only when the refusal was a rate limit. */
    val rateLimitResetAt: Instant? = null,
    /** Whether GitHub named the token's permissions as the reason, rather than the request or the issue. */
    val blamesToken: Boolean = false,
) : Exception(message)

/**
 * When a refused request may be retried, or null when the refusal wasn't a rate limit.
 *
 * GitHub answers an exhausted allowance with 403 or 429 and `X-RateLimit-Remaining: 0`, and a
 * secondary limit (too many requests too fast) with `Retry-After`, or with neither header and only
 * a message saying so. A plain 403 is a permission problem, which retrying won't fix.
 */
internal fun rateLimitResetAt(
    status: Int,
    header: (String) -> String?,
    body: String,
    now: Instant,
): Instant? {
    if (status != 403 && status != 429) return null
    header("Retry-After")?.trim()?.toLongOrNull()?.let { return now.plusSeconds(it) }
    val exhausted = header("X-RateLimit-Remaining")?.trim() == "0"
    if (exhausted) {
        header("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.let { return Instant.ofEpochSecond(it) }
    }
    return if (exhausted || status == 429 || body.contains("rate limit", ignoreCase = true)) {
        // GitHub's advice when it names no time: wait at least a minute.
        now.plusSeconds(60)
    } else {
        null
    }
}

/**
 * What a request that never got an HTTP answer ran into, worded for the tool window.
 *
 * The JDK client reports a timeout as [HttpTimeoutException] (connect timeouts included, as its
 * subclass), and everything else, from a refused connection to a host name that didn't resolve,
 * as some other [IOException], often with the real reason only in its cause. None of those is
 * worth telling apart for the user: the server can't be reached, and retrying later may help.
 */
internal fun classifyNetworkFailure(
    error: IOException,
    host: String?,
): NetworkUnavailableException {
    val server = host ?: "GitHub"
    return if (error is HttpTimeoutException) {
        NetworkUnavailableException(NetworkUnavailableException.Kind.TIMEOUT, host, "$server didn't answer in time.", error)
    } else {
        NetworkUnavailableException(
            NetworkUnavailableException.Kind.OFFLINE,
            host,
            "Couldn't reach $server. Check your network connection.",
            error,
        )
    }
}

/** How many times a request is sent before a transient failure is given up on: once, plus two retries. */
internal const val MAX_ATTEMPTS = 2

/** The pause before the retry; long enough for a proxy or load balancer hiccup to clear. */
internal val RETRY_DELAY = 2.seconds

/**
 * Whether a request that ended with [status], or never got an answer because of [failure], is
 * worth sending again.
 *
 * Only failures that say nothing about the request itself qualify: a gateway that couldn't reach
 * GitHub (502, 504), GitHub briefly unavailable (503), or no answer in time. Being offline isn't
 * retried, since a second later the network is just as gone, and neither is any 4xx: a rate limit,
 * a bad token or a missing repository won't change by asking again.
 */
internal fun isTransient(
    status: Int?,
    failure: NetworkUnavailableException? = null,
): Boolean = failure?.kind == NetworkUnavailableException.Kind.TIMEOUT || status in TRANSIENT_STATUSES

private val TRANSIENT_STATUSES = setOf(502, 503, 504)

/**
 * Whether [error] ended a request before any of it left for the server.
 *
 * Decides what a failed write may claim: without a connection nothing can have changed, while one
 * that broke or timed out later may have delivered the write and lost only the answer.
 */
internal fun neverSent(error: Throwable?): Boolean =
    error is HttpConnectTimeoutException ||
        error is ConnectException ||
        error is UnknownHostException ||
        error is NoRouteToHostException ||
        error is SSLHandshakeException

/** The account behind a token, as `/user` and its headers describe it. */
internal data class GitHubViewer(
    val login: String,
    /** Null when GitHub doesn't say, which is how a fine-grained token always answers. */
    val scopes: List<String>?,
)

/** `X-OAuth-Scopes` is a comma-separated list, and empty for a token that was granted none. */
internal fun parseScopes(header: String): List<String> = header.split(",").map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Whether a token granted [scopes] may change issues, or null when they don't settle it.
 *
 * `public_repo` counts although it only covers public repositories. A GitHub App's token can report
 * an empty list because its permissions aren't scopes, so an empty list only means "nothing" for
 * the other kinds.
 */
internal fun canWriteIssues(
    token: String,
    scopes: List<String>?,
): Boolean? =
    when {
        scopes == null -> null
        scopes.isEmpty() && APP_TOKEN_PREFIXES.any(token::startsWith) -> null
        else -> WRITE_SCOPES.any { it in scopes }
    }

private val WRITE_SCOPES = setOf("repo", "public_repo")

/** Tokens a GitHub App acts with, for a user and for an installation. */
private val APP_TOKEN_PREFIXES = listOf("ghu_", "ghs_")

/** One page of issues, with pull requests already dropped. */
internal data class GitHubIssuePage(
    val issues: List<GitHubIssueDto>,
    val hasNext: Boolean,
    /** Only the search endpoint counts its matches; the plain issue list doesn't. */
    val totalCount: Int? = null,
)

/**
 * Whether a `Link` header points at a further page.
 *
 * GitHub lists `next`, `last`, `first` and `prev` as needed, each as `<url>; rel="name"`, and leaves
 * the header out entirely when everything fit on one page.
 */
internal fun hasNextPage(link: String?): Boolean =
    link
        ?.split(",")
        .orEmpty()
        .any { part -> part.substringAfter(";", "").split(";").any { it.trim() == "rel=\"next\"" } }

/** REST client based on teh the JDK [HttpClient] */
internal class GitHubClient(
    private val baseUrl: String = "https://api.github.com",
    private val conditionalCache: ConditionalCache = ConditionalCache(),
    private val requestTimeout: Duration = Duration.ofSeconds(30),
) {
    private val http: HttpClient =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .build()

    /** The scopes each token was last seen with, by the token's digest. */
    private val scopesByToken = ConcurrentHashMap<String, List<String>>()

    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    /**
     * Free-text search needs `/search/issues`; every other filter is expressible on the plain
     * issue list, which has the far more generous rate limit, so text decides the route.
     *
     * Both endpoints say whether more pages follow in the `Link` header, which is the only reliable
     * signal: the issue list counts pull requests towards `per_page` and they are dropped here.
     */
    suspend fun fetchIssues(
        repo: RepoCoordinates,
        token: String?,
        query: IssueQuery,
    ): GitHubIssuePage {
        val search = query.text.isNotBlank()
        val response = getResponse(if (search) searchIssuesUri(repo, query) else listIssuesUri(repo, query), token)
        val hasNext = hasNextPage(response.headers().firstValue(LINK_HEADER).orElse(null))
        return if (search) {
            val result = json.decodeFromString<GitHubSearchResultDto>(response.body())
            GitHubIssuePage(result.items.filterNot { it.isPullRequest }, hasNext, result.totalCount)
        } else {
            val issues = json.decodeFromString<List<GitHubIssueDto>>(response.body())
            GitHubIssuePage(issues.filterNot { it.isPullRequest }, hasNext)
        }
    }

    /**
     * A single issue, asked for with the `full` media type so the response carries `body_html`
     * next to the Markdown source. The list endpoints deliberately stay on the default type:
     * rows only ever show the title, and rendered bodies would bloat every page.
     */
    suspend fun fetchIssue(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
    ): GitHubIssueDto = get(issueUri(repo, number), token, ACCEPT_FULL) { json.decodeFromString<GitHubIssueDto>(it) }

    @VisibleForTesting
    fun issueUri(
        repo: RepoCoordinates,
        number: Int,
    ): URI = URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/issues/$number")

    /**
     * Everything that happened to an issue after it was filed: comments, state changes, label and
     * assignee edits. One endpoint covers all of them, again on the `full` media type so comment
     * bodies arrive rendered.
     *
     * Pages are followed until one comes back short, up to [MAX_TIMELINE_PAGES]; a thread longer
     * than that is truncated rather than allowed to spend an unbounded number of requests.
     */
    suspend fun fetchTimeline(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
    ): List<GitHubTimelineEventDto> =
        buildList {
            for (page in 1..MAX_TIMELINE_PAGES) {
                val batch =
                    get(timelineUri(repo, number, page), token, ACCEPT_FULL) {
                        json.decodeFromString<List<GitHubTimelineEventDto>>(it)
                    }
                addAll(batch)
                if (batch.size < TIMELINE_PER_PAGE) break
            }
        }

    @VisibleForTesting
    fun timelineUri(
        repo: RepoCoordinates,
        number: Int,
        page: Int,
    ): URI =
        URI.create(
            "$baseUrl/repos/${repo.owner}/${repo.name}/issues/$number/timeline" +
                "?per_page=$TIMELINE_PER_PAGE&page=$page",
        )

    /**
     * Who a token belongs to, and what it may do.
     *
     * The scopes ride on a response header rather than in the body, and a fine-grained token gets no
     * such header at all — GitHub doesn't publish that kind of permission — so [GitHubViewer.scopes]
     * comes back null there rather than empty.
     */
    suspend fun fetchViewer(token: String): GitHubViewer {
        val response = getResponse(URI.create("$baseUrl/user"), token)
        return GitHubViewer(
            login = json.decodeFromString<GitHubUserDto>(response.body()).login,
            scopes = scopesIn(response),
        )
    }

    /**
     * What [token] may do according to GitHub's latest answer to a GET, or null when no answer said.
     *
     * Read off the answers as they arrive: one replayed from [conditionalCache] still carries the
     * scopes from when it was stored, and they can be edited without the token changing.
     */
    fun grantedScopes(token: String): List<String>? = scopesByToken[ConditionalCache.digest(token)]

    private fun scopesIn(response: HttpResponse<String>): List<String>? =
        response
            .headers()
            .firstValue(SCOPES_HEADER)
            .orElse(null)
            ?.let(::parseScopes)

    /**
     * The pull requests and branches opened for an issue, GitHub's "Development" section.
     */
    suspend fun fetchDevelopment(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
    ): GitHubDevelopmentDto =
        graphQl(repo, token, number, DEVELOPMENT_QUERY) {
            json.decodeFromString<GitHubGraphQlResponse<GitHubRepositoryDataDto<GitHubDevelopmentDto>>>(it)
        }

    /**
     * The project boards the issue sits on, with the fields each board keeps for it.
     */
    suspend fun fetchProjectItems(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
    ): GitHubProjectItemsDto =
        graphQl(repo, token, number, PROJECTS_QUERY) {
            json.decodeFromString<GitHubGraphQlResponse<GitHubRepositoryDataDto<GitHubProjectItemsDto>>>(it)
        }

    /**
     * The `/graphql` endpoint next to the REST base: `api.github.com/graphql` for github.com, and
     * `HOST/api/graphql` for an Enterprise install, whose REST lives under `HOST/api/v3`.
     */
    @VisibleForTesting
    fun graphQlUri(): URI =
        URI.create(
            if (baseUrl.endsWith(ENTERPRISE_REST_PATH)) {
                baseUrl.removeSuffix(ENTERPRISE_REST_PATH) + "/api/graphql"
            } else {
                "$baseUrl/graphql"
            },
        )

    /** Runs [query] for one issue and unwraps `data.repository.issue`, which is all any of them ask for. */
    private suspend fun <T> graphQl(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
        query: String,
        decode: (String) -> GitHubGraphQlResponse<GitHubRepositoryDataDto<T>>,
    ): T {
        if (token.isNullOrBlank()) throw GitHubApiException("The GitHub GraphQL API needs a token.")
        val payload =
            buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("owner", repo.owner)
                    put("name", repo.name)
                    put("number", number)
                }
            }
        val response = postQuery(graphQlUri(), token, json.encodeToString(JsonObject.serializer(), payload), decode)
        return response.data?.repository?.issue
            ?: throw GitHubApiException(
                response.errors.firstOrNull()?.message ?: "GitHub GraphQL returned no data for issue #$number.",
            )
    }

    /**
     * [markdown] as GitHub renders it in [repo], where `#123` and `@login` become links. It only
     * reads, so it is sent like a GraphQL query, retries included.
     */
    suspend fun renderMarkdown(
        repo: RepoCoordinates,
        token: String?,
        markdown: String,
    ): String {
        val payload =
            buildJsonObject {
                put("text", markdown)
                put("mode", "gfm")
                put("context", "${repo.owner}/${repo.name}")
            }
        return postQuery(URI.create("$baseUrl/markdown"), token, json.encodeToString(JsonObject.serializer(), payload)) { it }
    }

    /** Posts a comment, answered in the same shape a comment has in the timeline. */
    suspend fun addComment(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
        body: String,
    ): GitHubTimelineEventDto {
        val uri = URI.create("${issueUri(repo, number)}/comments")
        return write("POST", uri, token, repo, number, buildJsonObject { put("body", body) }) {
            // Only the timeline names its entries; a comment on its own doesn't say it is one.
            json.decodeFromString<GitHubTimelineEventDto>(it).copy(event = "commented")
        }
    }

    suspend fun setState(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
        change: IssueStateChange,
    ): GitHubIssueDto =
        updateIssue(
            repo,
            token,
            number,
            buildJsonObject {
                when (change) {
                    is IssueStateChange.Close -> {
                        put("state", "closed")
                        put("state_reason", change.reason.apiParam())
                    }

                    IssueStateChange.Reopen -> {
                        put("state", "open")
                        put("state_reason", "reopened")
                    }
                }
            },
        )

    /**
     * Replaces whichever fields [change] names, all in one request.
     *
     * Without push access GitHub drops label and assignee changes and still answers 200, so the
     * caller has to compare the returned issue with what it asked for.
     */
    suspend fun updateFields(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
        change: IssueFieldsChange,
    ): GitHubIssueDto =
        updateIssue(
            repo,
            token,
            number,
            buildJsonObject {
                change.title?.let { put("title", it) }
                change.labels?.let { put("labels", it.toJsonArray()) }
                change.assignees?.let { put("assignees", it.toJsonArray()) }
                when (val milestone = change.milestone) {
                    null -> Unit

                    // An explicit null takes the milestone away; leaving the key out wouldn't.
                    MilestoneChange.Clear -> put("milestone", JsonNull)

                    is MilestoneChange.Set -> put("milestone", milestone.milestone.number)
                }
            },
        )

    private suspend fun updateIssue(
        repo: RepoCoordinates,
        token: String?,
        number: Int,
        changes: JsonObject,
    ): GitHubIssueDto = write("PATCH", issueUri(repo, number), token, repo, number, changes) { json.decodeFromString<GitHubIssueDto>(it) }

    /** Files [draft]. As with [updateFields], GitHub may leave out fields the user can't set. */
    suspend fun createIssue(
        repo: RepoCoordinates,
        token: String?,
        draft: IssueDraft,
    ): GitHubIssueDto {
        val payload =
            buildJsonObject {
                put("title", draft.title)
                if (draft.body.isNotBlank()) put("body", draft.body)
                if (draft.labels.isNotEmpty()) put("labels", draft.labels.toJsonArray())
                if (draft.assignees.isNotEmpty()) put("assignees", draft.assignees.toJsonArray())
                draft.milestone?.let { put("milestone", it.number) }
            }
        val uri = URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/issues")
        return write("POST", uri, token, repo, null, payload) { json.decodeFromString<GitHubIssueDto>(it) }
    }

    suspend fun fetchLabels(
        repo: RepoCoordinates,
        token: String?,
    ): List<GitHubLabelDto> =
        get(URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/labels?per_page=$OPTIONS_PER_PAGE"), token) {
            json.decodeFromString<List<GitHubLabelDto>>(it)
        }

    suspend fun fetchMilestones(
        repo: RepoCoordinates,
        token: String?,
    ): List<GitHubMilestoneDto> =
        get(
            URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/milestones?state=all&per_page=$OPTIONS_PER_PAGE"),
            token,
        ) { json.decodeFromString<List<GitHubMilestoneDto>>(it) }

    /** Users the repo can assign issues to; needs push access, so it 403s for most read-only tokens. */
    suspend fun fetchAssignableUsers(
        repo: RepoCoordinates,
        token: String?,
    ): List<GitHubUserDto> =
        get(URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/assignees?per_page=$OPTIONS_PER_PAGE"), token) {
            json.decodeFromString<List<GitHubUserDto>>(it)
        }

    @VisibleForTesting
    fun listIssuesUri(
        repo: RepoCoordinates,
        query: IssueQuery,
    ): URI {
        val params =
            buildList {
                add("state" to query.state.listParam())
                add("sort" to query.sortField.apiParam())
                add("direction" to query.sortDirection.apiParam())
                add("per_page" to query.limit.toString())
                add("page" to query.page.toString())
                if (query.labels.isNotEmpty()) add("labels" to query.labels.joinToString(","))
                query.author?.let { add("creator" to it) }
                when (val assignee = query.assignee) {
                    null -> Unit
                    AssigneeFilter.Unassigned -> add("assignee" to "none")
                    is AssigneeFilter.User -> add("assignee" to assignee.login)
                }
                when (val milestone = query.milestone) {
                    null -> Unit
                    MilestoneFilter.None -> add("milestone" to "none")
                    is MilestoneFilter.Named -> add("milestone" to milestone.milestone.number.toString())
                }
            }.joinToString("&") { (name, value) -> "$name=${encode(value)}" }
        return URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/issues?$params")
    }

    @VisibleForTesting
    fun searchIssuesUri(
        repo: RepoCoordinates,
        query: IssueQuery,
    ): URI {
        val terms =
            buildList {
                add("repo:${repo.owner}/${repo.name}")
                add("is:issue")
                query.state.searchTerm()?.let(::add)
                query.labels.forEach { add("label:${quote(it)}") }
                query.author?.let { add("author:$it") }
                when (val assignee = query.assignee) {
                    null -> Unit
                    AssigneeFilter.Unassigned -> add("no:assignee")
                    is AssigneeFilter.User -> add("assignee:${assignee.login}")
                }
                when (val milestone = query.milestone) {
                    null -> Unit
                    MilestoneFilter.None -> add("no:milestone")
                    is MilestoneFilter.Named -> add("milestone:${quote(milestone.milestone.title)}")
                }
                add(query.text.trim())
            }
        val params =
            "q=${encode(terms.joinToString(" "))}" +
                "&sort=${query.sortField.apiParam()}" +
                "&order=${query.sortDirection.apiParam()}" +
                "&per_page=${query.limit}" +
                "&page=${query.page}"
        return URI.create("$baseUrl/search/issues?$params")
    }

    private suspend fun <T> get(
        uri: URI,
        token: String?,
        accept: String = ACCEPT_JSON,
        decode: (String) -> T,
    ): T = decode(getResponse(uri, token, accept).body())

    /**
     * The whole response, for the calls that care about a header rather than the body: whether
     * more pages follow is in `Link`, and what a token is allowed to do is in `X-OAuth-Scopes`.
     *
     * Every GET is conditional: when an earlier answer to the same request carried an `ETag`, GitHub
     * is asked whether it changed, and a `304 Not Modified` hands back that earlier answer. An
     * unchanged refresh then costs no rate limit, and its rows compare equal to those on screen, so
     * the list isn't redrawn either.
     */
    private suspend fun getResponse(
        uri: URI,
        token: String?,
        accept: String = ACCEPT_JSON,
    ): HttpResponse<String> =
        withContext(Dispatchers.IO) {
            val key = ConditionalCache.key(uri, accept, token)
            val cached = conditionalCache.get(key)
            val requestBuilder = requestTo(uri, token, accept).GET()
            cached?.let(ConditionalCache::etagOf)?.let { requestBuilder.header(ConditionalCache.IF_NONE_MATCH_HEADER, it) }

            val response = send(requestBuilder.build(), retry = true)
            scopesIn(response)?.let { scopesByToken[key.tokenDigest] = it }
            if (response.statusCode() == HTTP_NOT_MODIFIED && cached != null) {
                return@withContext cached
            }
            if (response.statusCode() !in 200..299) {
                conditionalCache.remove(key)
                thisLogger().warn("GET:GitHub API returned ${response.statusCode()} for ${uri.path}")
                throw failure(response)
            }

            conditionalCache.store(key, response)
            response
        }

    /**
     * GraphQL is one POST to one address; the query travels in the body rather than the path.
     * It only reads, so it may be retried like a GET.
     */
    private suspend fun <T> postQuery(
        uri: URI,
        token: String?,
        body: String,
        decode: (String) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val request =
                requestTo(uri, token, ACCEPT_JSON)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build()

            val response = send(request, retry = true)
            if (response.statusCode() !in 200..299) {
                thisLogger().warn("POST:GitHub API returned ${response.statusCode()} for ${uri.path}")
                throw failure(response)
            }

            decode(response.body())
        }

    /**
     * Sends a change to issue [number] of [repo], or to the repository's issues when that is null.
     *
     * It is sent once and never retried. When it may have arrived without GitHub confirming it, it
     * fails with [WriteOutcomeUnknownException] rather than as an ordinary failure, so nobody is
     * told that trying again is safe.
     */
    private suspend fun <T> write(
        method: String,
        uri: URI,
        token: String?,
        repo: RepoCoordinates,
        number: Int?,
        payload: JsonObject,
        decode: (String) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(JsonObject.serializer(), payload)
            val request =
                requestTo(uri, token, ACCEPT_FULL)
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body))
                    .build()

            val response =
                try {
                    send(request, retry = false)
                } catch (e: NetworkUnavailableException) {
                    if (neverSent(e.cause)) throw e
                    forgetIssue(repo, number)
                    throw unconfirmed(uri, e)
                }
            val status = response.statusCode()
            if (status !in 200..299) {
                thisLogger().warn("$method:GitHub API returned $status for ${uri.path}")
                if (status >= 500) {
                    forgetIssue(repo, number)
                    throw unconfirmed(uri, GitHubApiException(describeWriteError(response), status))
                }
                throw failure(response, ::describeWriteError)
            }

            forgetIssue(repo, number)
            try {
                decode(response.body())
            } catch (e: SerializationException) {
                // Accepted, but the answer can't be read, so there is nothing to update the views with.
                throw unconfirmed(uri, e)
            }
        }

    private fun unconfirmed(
        uri: URI,
        cause: Throwable,
    ) = WriteOutcomeUnknownException(uri.host, "${uri.host ?: "GitHub"} didn't confirm the change.", cause)

    /**
     * Drops the stored answers a write to issue [number] makes out of date: the issue with
     * everything below it, and every list it could appear in. Searches span repositories, so all
     * of them go; the price is one full download each.
     */
    private fun forgetIssue(
        repo: RepoCoordinates,
        number: Int?,
    ) {
        val lists = URI.create("$baseUrl/repos/${repo.owner}/${repo.name}/issues").path
        val search = URI.create("$baseUrl/search/issues").path
        val issue = number?.let { "$lists/$it" }
        conditionalCache.removeIf { key ->
            val path = key.uri.path
            path == lists || path == search || (issue != null && (path == issue || path.startsWith("$issue/")))
        }
    }

    /** What every request to GitHub carries, whichever method it ends up using. */
    private fun requestTo(
        uri: URI,
        token: String?,
        accept: String,
    ): HttpRequest.Builder =
        HttpRequest
            .newBuilder(uri)
            .timeout(requestTimeout)
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2026-03-10")
            .apply { if (!token.isNullOrBlank()) header("Authorization", "Bearer $token") }

    /**
     * Sends [request], turning a failure to reach the server into [NetworkUnavailableException].
     *
     * With [retry], it is sent once more after [RETRY_DELAY] when the first try failed in a way
     * [isTransient] says may clear by itself. Only pass true for a request that just reads: one that
     * timed out may still have been carried out, so sending a write again could apply it twice.
     */
    private suspend fun send(
        request: HttpRequest,
        retry: Boolean,
    ): HttpResponse<String> {
        val maxAttempts = if (retry) MAX_ATTEMPTS else 1
        var attempt = 1
        while (true) {
            val response =
                try {
                    // Callers already run on IO; saying so here too keeps the blocking send off any
                    // other dispatcher should one ever call this directly. Same-dispatcher switches are free.
                    withContext(Dispatchers.IO) { http.send(request, HttpResponse.BodyHandlers.ofString()) }
                } catch (e: IOException) {
                    val failure = classifyNetworkFailure(e, request.uri().host)
                    thisLogger().info("${request.method()}:GitHub unreachable for ${request.uri().path} (attempt $attempt): $e")
                    if (attempt < maxAttempts && isTransient(null, failure)) {
                        attempt++
                        delay(RETRY_DELAY)
                        continue
                    }
                    throw failure
                }
            if (attempt < maxAttempts && isTransient(response.statusCode())) {
                thisLogger().info("${request.method()}:GitHub answered ${response.statusCode()} for ${request.uri().path}, retrying")
                attempt++
                delay(RETRY_DELAY)
                continue
            }
            return response
        }
    }

    private fun failure(
        response: HttpResponse<String>,
        describe: (HttpResponse<String>) -> String = { describeError(it.statusCode()) },
    ): GitHubApiException {
        val status = response.statusCode()
        val resetAt = rateLimitResetAt(status, { response.headers().firstValue(it).orElse(null) }, response.body(), Instant.now())
        return if (resetAt != null) {
            GitHubApiException("GitHub rate limit exceeded ($status).", status, resetAt)
        } else {
            GitHubApiException(describe(response), status, blamesToken = status == 403 && blamesToken(response.body()))
        }
    }

    /**
     * Whether a 403 is about the token. A locked issue or an archived repository is refused with the
     * same status, but the wording for a missing permission is fixed: "Resource not accessible by
     * personal access token", or "by integration" for a GitHub App's token.
     */
    private fun blamesToken(body: String): Boolean = errorReason(body)?.startsWith(TOKEN_REFUSAL, ignoreCase = true) == true

    private fun describeError(status: Int): String =
        when (status) {
            401 -> "Authentication failed (401). Check your GitHub token."
            403 -> "Access forbidden (403). Check the token's access to this repository."
            404 -> "Repository not found (404). Check the owner/name and token scope."
            422 -> "GitHub rejected the search query (422)."
            else -> "GitHub API request failed with status $status."
        }

    /**
     * A refused write in GitHub's own words, since the reason is specific to what was sent: a locked
     * conversation, an archived repository, a missing title.
     */
    private fun describeWriteError(response: HttpResponse<String>): String {
        val status = response.statusCode()
        // GitHub says just "Not Found" to a token that may not write, which helps nobody.
        if (status == 401 || status == 404) return describeError(status)
        val reason = errorReason(response.body())
        return "GitHub refused the change ($status)" + if (reason == null) "." else ": $reason"
    }

    /** The `message` of an error body and the details in its `errors`, or null when it has neither. */
    private fun errorReason(body: String): String? {
        val error =
            try {
                json.parseToJsonElement(body) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: return null
        val details = (error["errors"] as? JsonArray).orEmpty().mapNotNull(::errorDetail)
        return (listOfNotNull(error.text("message")) + details).joinToString("; ").ifBlank { null }
    }

    /** GitHub lists errors as plain strings or as objects, which may only name a field and a code. */
    private fun errorDetail(error: JsonElement): String? =
        when (error) {
            is JsonPrimitive -> {
                error.contentOrNull
            }

            is JsonObject -> {
                error.text("message")
                    ?: listOfNotNull(error.text("field"), error.text("code")).joinToString(" ").ifBlank { null }
            }

            else -> {
                null
            }
        }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val ACCEPT_JSON = "application/vnd.github+json"

        /** Adds `body_html` (and `body_text`) alongside the Markdown source. */
        const val ACCEPT_FULL = "application/vnd.github.full+json"

        /** How every refusal over a token's missing permission starts. */
        const val TOKEN_REFUSAL = "Resource not accessible by "

        /** Where GitHub lists what a classic token was granted; absent for fine-grained ones. */
        const val SCOPES_HEADER = "X-OAuth-Scopes"

        /** Where GitHub says whether more pages follow; RFC 8288 format. */
        const val LINK_HEADER = "Link"

        const val HTTP_NOT_MODIFIED = 304

        /** Filter dropdowns list every value at once; GitHub caps a page at 100. */
        const val OPTIONS_PER_PAGE = 100

        const val TIMELINE_PER_PAGE = 100

        /** 500 entries is far past what anyone scrolls, and bounds the requests one issue can cost. */
        const val MAX_TIMELINE_PAGES = 5

        /** Enterprise serves REST under this suffix and GraphQL as a sibling of it. */
        const val ENTERPRISE_REST_PATH = "/api/v3"

        /** Sidebar sections list what they have; an issue with more linked than this is unusual. */
        const val GRAPHQL_NODES = 20

        /** A board can carry a good few columns, and we show whichever of them are filled in. */
        const val PROJECT_FIELDS = 30

        /**
         * `$` is the sigil for a GraphQL variable, so every one of them has to survive Kotlin's own
         * reading of the string.
         */
        const val DOLLAR = "$"

        val DEVELOPMENT_QUERY =
            """
            query(${DOLLAR}owner: String!, ${DOLLAR}name: String!, ${DOLLAR}number: Int!) {
              repository(owner: ${DOLLAR}owner, name: ${DOLLAR}name) {
                issue(number: ${DOLLAR}number) {
                  closedByPullRequestsReferences(first: $GRAPHQL_NODES, includeClosedPrs: true) {
                    nodes { number title url state isDraft }
                  }
                  linkedBranches(first: $GRAPHQL_NODES) {
                    nodes { ref { name repository { url } } }
                  }
                }
              }
            }
            """.trimIndent()

        /**
         * Every field type worth showing is asked for in one selection set, so a board's own columns
         * — status, size, estimate, start and target dates, iteration — come back whatever the user
         * called them. Types we don't list arrive as empty objects and are dropped on the way in.
         */
        val PROJECTS_QUERY =
            """
            query(${DOLLAR}owner: String!, ${DOLLAR}name: String!, ${DOLLAR}number: Int!) {
              repository(owner: ${DOLLAR}owner, name: ${DOLLAR}name) {
                issue(number: ${DOLLAR}number) {
                  projectItems(first: $GRAPHQL_NODES) {
                    nodes {
                      project { title url }
                      fieldValues(first: $PROJECT_FIELDS) {
                        nodes {
                          ... on ProjectV2ItemFieldTextValue { text field { ... on ProjectV2FieldCommon { name } } }
                          ... on ProjectV2ItemFieldNumberValue { number field { ... on ProjectV2FieldCommon { name } } }
                          ... on ProjectV2ItemFieldDateValue { date field { ... on ProjectV2FieldCommon { name } } }
                          ... on ProjectV2ItemFieldSingleSelectValue { name field { ... on ProjectV2FieldCommon { name } } }
                          ... on ProjectV2ItemFieldIterationValue { title field { ... on ProjectV2FieldCommon { name } } }
                        }
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent()

        fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

        /** Label names and milestone titles may contain spaces, which would split the search term. */
        fun quote(value: String): String = "\"" + value.replace("\"", "") + "\""

        fun Set<String>.toJsonArray(): JsonArray = JsonArray(map(::JsonPrimitive))

        fun IssueCloseReason.apiParam(): String =
            when (this) {
                IssueCloseReason.COMPLETED -> "completed"
                IssueCloseReason.NOT_PLANNED -> "not_planned"
            }

        fun IssueStateFilter.listParam(): String =
            when (this) {
                IssueStateFilter.OPEN -> "open"
                IssueStateFilter.CLOSED -> "closed"
                IssueStateFilter.ALL -> "all"
            }

        fun IssueStateFilter.searchTerm(): String? =
            when (this) {
                IssueStateFilter.OPEN -> "is:open"
                IssueStateFilter.CLOSED -> "is:closed"
                IssueStateFilter.ALL -> null
            }

        fun IssueSortField.apiParam(): String =
            when (this) {
                IssueSortField.CREATED -> "created"
                IssueSortField.UPDATED -> "updated"
                IssueSortField.COMMENTS -> "comments"
                IssueSortField.NUMBER -> "created"
            }

        fun IssueSortDirection.apiParam(): String =
            when (this) {
                IssueSortDirection.ASC -> "asc"
                IssueSortDirection.DESC -> "desc"
            }
    }
}
