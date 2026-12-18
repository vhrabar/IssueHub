package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueDetail
import com.github.vhrabar.issuehub.model.IssueDevelopment
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueLabel
import com.github.vhrabar.issuehub.model.IssueLinkedBranch
import com.github.vhrabar.issuehub.model.IssueLinkedPullRequest
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.IssuePage
import com.github.vhrabar.issuehub.model.IssueProjectField
import com.github.vhrabar.issuehub.model.IssueProjectItem
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.model.PullRequestState
import com.github.vhrabar.issuehub.provider.AccountVerification
import com.github.vhrabar.issuehub.provider.AuthenticationRequiredException
import com.github.vhrabar.issuehub.provider.IdeAccountImporter
import com.github.vhrabar.issuehub.provider.ImportableAccount
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.RateLimitedException
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.github.vhrabar.issuehub.provider.WriteOutcomeUnknownException
import com.github.vhrabar.issuehub.settings.IssueHubAccount
import com.github.vhrabar.issuehub.settings.IssueHubAccounts
import com.github.vhrabar.issuehub.settings.IssueHubProjectSettings
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.map

private fun GitHubUserDto.toActor(): IssueActor = IssueActor(login, avatarUrl)

internal fun GitHubIssueDto.toIssue(): Issue =
    Issue(
        id = number,
        displayNumber = "#$number",
        title = title,
        state =
            when (state) {
                "open" -> IssueState.OPEN
                "closed" -> IssueState.CLOSED
                else -> IssueState.OTHER
            },
        body = body,
        labels = labels.map { IssueLabel(it.name, it.color) },
        // `assignees` is the whole list and `assignee` the first of it; older payloads only carry the latter.
        assignees = assignees.ifEmpty { listOfNotNull(assignee) }.map { it.toActor() },
        milestone = milestone?.let { IssueMilestone(it.number, it.title) },
        author = user?.toActor(),
        commentCount = comments,
        url = htmlUrl,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

internal fun GitHubDevelopmentDto.toDevelopment(): IssueDevelopment =
    IssueDevelopment(
        pullRequests =
            pullRequests?.nodes.orEmpty().filterNotNull().map { pr ->
                IssueLinkedPullRequest(
                    displayNumber = "#${pr.number}",
                    title = pr.title,
                    url = pr.url,
                    state =
                        when {
                            pr.state.equals("MERGED", ignoreCase = true) -> PullRequestState.MERGED
                            pr.state.equals("CLOSED", ignoreCase = true) -> PullRequestState.CLOSED
                            pr.isDraft -> PullRequestState.DRAFT
                            else -> PullRequestState.OPEN
                        },
                )
            },
        branches =
            branches?.nodes.orEmpty().filterNotNull().mapNotNull { branch ->
                val name = branch.ref?.name ?: return@mapNotNull null
                // GraphQL gives the repository, not the branch page; the web address is derived from it.
                val repositoryUrl = branch.ref.repository?.url
                IssueLinkedBranch(name, repositoryUrl?.let { "$it/tree/$name" })
            },
    )

internal fun GitHubProjectItemsDto.toProjectItems(): List<IssueProjectItem> =
    projectItems?.nodes.orEmpty().filterNotNull().mapNotNull { item ->
        val project = item.project ?: return@mapNotNull null
        IssueProjectItem(
            title = project.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null,
            url = project.url,
            fields =
                item.fieldValues
                    ?.nodes
                    .orEmpty()
                    .filterNotNull()
                    .mapNotNull { it.toProjectField() },
        )
    }

/**
 * A board cell as one name/value pair, or null when there is nothing to show: a field type the
 * query doesn't ask about arrives as an empty object, and an unset field carries no value.
 */
private fun GitHubProjectFieldValueDto.toProjectField(): IssueProjectField? {
    val name = field?.name?.takeIf { it.isNotBlank() } ?: return null
    val value =
        text?.takeIf { it.isNotBlank() }
            ?: this.name?.takeIf { it.isNotBlank() }
            ?: title?.takeIf { it.isNotBlank() }
            ?: date?.takeIf { it.isNotBlank() }
            ?: number?.let { formatFieldNumber(it) }
            ?: return null
    return IssueProjectField(name, value)
}

/** Sizes and estimates are whole numbers far more often than not, and read better without the `.0`. */
private fun formatFieldNumber(value: Double): String {
    val whole = value.toLong()
    return if (value == whole.toDouble()) whole.toString() else value.toString()
}

private val IGNORED_TIMELINE_EVENTS = setOf("subscribed", "unsubscribed", "mentioned")

internal fun GitHubTimelineEventDto.toTimelineItem(): IssueTimelineItem? {
    val at = createdAt ?: return null
    val who = (actor ?: user)?.toActor()
    return when (event) {
        "commented" -> {
            IssueTimelineItem.Comment(
                actor = who,
                at = at,
                body = body,
                bodyHtml = bodyHtml,
                url = htmlUrl,
                edited = updatedAt != null && updatedAt != createdAt,
            )
        }

        "closed" -> {
            IssueTimelineItem.StateChange(who, at, IssueState.CLOSED, stateReason)
        }

        "reopened" -> {
            IssueTimelineItem.StateChange(who, at, IssueState.OPEN)
        }

        "labeled", "unlabeled" -> {
            label?.let { IssueTimelineItem.LabelChange(who, at, IssueLabel(it.name, it.color), added = event == "labeled") }
        }

        "assigned", "unassigned" -> {
            assignee?.let { IssueTimelineItem.AssigneeChange(who, at, it.toActor(), added = event == "assigned") }
        }

        "milestoned", "demilestoned" -> {
            milestone?.let {
                IssueTimelineItem.MilestoneChange(
                    actor = who,
                    at = at,
                    milestone = IssueMilestone(IssueMilestone.NUMBER_UNKNOWN, it.title),
                    added = event == "milestoned",
                )
            }
        }

        "renamed" -> {
            rename?.let { IssueTimelineItem.Renamed(who, at, it.from, it.to) }
        }

        "cross-referenced" -> {
            source?.issue?.let {
                IssueTimelineItem.CrossReferenced(
                    actor = who,
                    at = at,
                    displayNumber = "#${it.number}",
                    title = it.title,
                    url = it.htmlUrl,
                    isPullRequest = it.isPullRequest,
                )
            }
        }

        "referenced" -> {
            commitId?.let { IssueTimelineItem.Referenced(who, at, it, commitUrl?.let(::commitWebUrl)) }
        }

        null -> {
            null
        }

        else -> {
            IssueTimelineItem.Unknown(who, at, event)
        }
    }
}

/**
 * Turns the API address of a commit into the page a browser can actually show:
 * `api.github.com/repos/OWNER/NAME/commits/SHA` is served as JSON, the commit people mean lives at
 * `github.com/OWNER/NAME/commit/SHA`.
 *
 * The owner and name come from the URL itself rather than the repo we're looking at, because a
 * commit that references an issue may well live in a fork. Enterprise installs put the API under
 * `HOST/api/v3` instead of an `api.` host, so both spellings are undone. Null when the address
 * isn't one we recognise, which leaves the entry showing a plain sha instead of a dead link.
 */
internal fun commitWebUrl(apiUrl: String): String? {
    val base = apiUrl.substringBefore(API_REPOS_PATH, missingDelimiterValue = "").ifEmpty { return null }
    val path = apiUrl.substringAfter(API_REPOS_PATH)
    if (API_COMMITS_PATH !in path) return null
    val host = base.removeSuffix("/api/v3").replace("://api.", "://")
    return "$host/${path.replaceFirst(API_COMMITS_PATH, WEB_COMMIT_PATH)}"
}

/**
 * Whether [this] failure is one an account would fix, and which kind.
 *
 * With a token, only 401 means the token itself is bad; 403 and 404 can be a token that is fine but
 * lacks access, which the regular error already explains. Without one, GitHub hides private
 * repositories behind 404 and rate-limits anonymous callers with 403, so all three ask for an account.
 */
internal fun GitHubApiException.asAuthenticationFailure(hasToken: Boolean): AuthenticationRequiredException? =
    when {
        // An anonymous caller hitting the limit is better told when it lifts, with the account as the way out.
        rateLimitResetAt != null -> {
            null
        }

        hasToken && status == 401 -> {
            AuthenticationRequiredException(AuthenticationRequiredException.Reason.REJECTED, message.orEmpty(), this)
        }

        !hasToken && status in ANONYMOUS_REFUSALS -> {
            AuthenticationRequiredException(AuthenticationRequiredException.Reason.MISSING, message.orEmpty(), this)
        }

        else -> {
            null
        }
    }

/** A rate-limit refusal in provider-neutral terms; null for any other failure. */
internal fun GitHubApiException.asRateLimit(hasToken: Boolean): RateLimitedException? =
    rateLimitResetAt?.let { RateLimitedException(it, authenticated = hasToken, message.orEmpty(), this) }

/** [this] failure as the shared exception the UI has an answer for, or itself when there is none. */
internal fun GitHubApiException.asProviderFailure(hasToken: Boolean): Exception =
    asRateLimit(hasToken) ?: asAuthenticationFailure(hasToken) ?: this

private val ANONYMOUS_REFUSALS = setOf(401, 403, 404)

private const val API_REPOS_PATH = "/repos/"
private const val API_COMMITS_PATH = "/commits/"
private const val WEB_COMMIT_PATH = "/commit/"

class GitHubIssueProvider :
    IssueProvider,
    IssueWriter {
    /** One client per server: a user can hold a github.com account and an Enterprise one at once. */
    private val clients = ConcurrentHashMap<String, GitHubClient>()

    /**
     * Where GitHub refused a write because of the token, by account id and repository: a fine-grained
     * token is granted access per repository. Kept until the IDE restarts; an account that is added
     * again gets a new id, and so a new chance.
     */
    private val refusedWrites = ConcurrentHashMap.newKeySet<Pair<String, RepoCoordinates>>()

    override val identifier = PROVIDER_IDENTIFIER
    override val displayName = "GitHub"
    override val defaultServerUrl = DEFAULT_SERVER_URL

    override fun isApplicable(project: Project): Boolean = detect(project) != null

    override fun sourceLabel(project: Project): String? = detect(project)?.toString()

    /**
     * Confirms a token by asking who it belongs to, and reads what it may do off the response.
     *
     * A token that GitHub won't publish scopes for is not a token without permissions, so nothing is
     * reported missing there; the sidebar's Projects section will say for itself if it can't read.
     */
    override suspend fun verifyToken(
        serverUrl: String,
        token: String,
    ): AccountVerification {
        val viewer = client(serverUrl).fetchViewer(token)
        return AccountVerification(
            login = viewer.login,
            grantedScopes = viewer.scopes,
            missingScopes =
                viewer.scopes
                    ?.takeIf { granted -> PROJECT_SCOPES.none { it in granted } }
                    ?.let { listOf(PROJECT_SCOPES.first()) }
                    .orEmpty(),
            canWriteIssues = canWriteIssues(token, viewer.scopes),
        )
    }

    /** GitHub's token page, pre-filled with the scopes IssueHub asks for. */
    override fun tokenPageUrl(serverUrl: String): String =
        "${webUrl(serverUrl)}/settings/tokens/new?scopes=repo,read:project&description=IssueHub"

    override fun tokenHint(): String = IssueHubBundle["settings.github.tokenHint"]

    /**
     * The accounts the IDE's own GitHub plugin holds, when that plugin is installed.
     *
     * There is an importer registered only while that plugin is loaded, so an empty list here is
     * the "not installed" answer, and the catch covers the rest: its account API is internal to the
     * IDE and has changed shape before. Either way the user still has the token field, so a failure
     * costs a shortcut rather than the feature.
     */
    override suspend fun importableAccounts(): List<ImportableAccount> =
        IdeAccountImporter.forProvider(PROVIDER_IDENTIFIER).flatMap { importer ->
            runCatching { importer.accounts() }
                .onFailure { thisLogger().info("Could not read the IDE's GitHub accounts", it) }
                .getOrDefault(emptyList())
        }

    override suspend fun fetchIssues(
        project: Project,
        query: IssueQuery,
    ): IssuePage {
        val repo = detect(project) ?: return IssuePage(emptyList())
        val session = session(repo)
        val (client, token) = session
        return try {
            val page = client.fetchIssues(repo, token, query)
            rememberWriteAccess(session)
            IssuePage(page.issues.map { it.toIssue() }, page.hasNext, page.totalCount)
        } catch (e: GitHubApiException) {
            throw e.asProviderFailure(hasToken = !token.isNullOrBlank())
        }
    }

    /**
     * Re-reads the issue rather than trusting the list row, then the history behind it, then the
     * two things only GraphQL knows: what is being built for the issue, and where it sits on a board.
     *
     * Every request after the first is allowed to fail on its own. A rate-limited timeline shouldn't
     * cost the user the description, and a token without `read:project` shouldn't cost them the
     * development links — a section that couldn't be read comes back null and says so, which is not
     * the same answer as an empty one.
     */
    override suspend fun fetchIssueDetail(
        project: Project,
        issue: Issue,
    ): IssueDetail? {
        val repo = detect(project) ?: return null
        val (client, token) = session(repo)
        val dto = client.fetchIssue(repo, token, issue.id)
        val timeline =
            runCatching { client.fetchTimeline(repo, token, issue.id) }
                .getOrDefault(emptyList())
                .filterNot { it.event in IGNORED_TIMELINE_EVENTS }
                .mapNotNull { it.toTimelineItem() }
        return IssueDetail(
            issue = dto.toIssue(),
            bodyHtml = dto.bodyHtml,
            timeline = timeline,
            development = runCatching { client.fetchDevelopment(repo, token, issue.id).toDevelopment() }.getOrNull(),
            projects = runCatching { client.fetchProjectItems(repo, token, issue.id).toProjectItems() }.getOrNull(),
        )
    }

    /**
     * Each dimension is fetched independently: `/assignees` needs push access and 403s for
     * read-only tokens, and losing the assignee dropdown shouldn't cost us labels too.
     */
    override suspend fun fetchFilterOptions(project: Project): IssueFilterOptions {
        val repo = detect(project) ?: return IssueFilterOptions()
        val (client, token) = session(repo)
        val assignees = runCatching { client.fetchAssignableUsers(repo, token).map { it.login } }.getOrDefault(emptyList())
        return IssueFilterOptions(
            labels =
                runCatching { client.fetchLabels(repo, token).map { IssueLabel(it.name, it.color) } }
                    .getOrDefault(emptyList()),
            assignees = assignees,
            milestones =
                runCatching { client.fetchMilestones(repo, token).map { IssueMilestone(it.number, it.title) } }
                    .getOrDefault(emptyList()),
            // GitHub has no "issue authors" endpoint; collaborators are the closest cheap stand-in.
            authors = assignees,
            currentUser = currentLogin(repo),
        )
    }

    /**
     * Without an account GitHub takes no changes at all; with one, it depends on the token's scopes,
     * and on whether GitHub has already refused it for this repository.
     */
    override fun canWrite(project: Project): WriteAccess {
        val repo = detect(project) ?: return WriteAccess.DENIED
        val account = accountOn(repo) ?: return WriteAccess.DENIED
        if (account.id to repo in refusedWrites) return WriteAccess.DENIED
        return when (account.canWriteIssues) {
            true -> WriteAccess.ALLOWED
            false -> WriteAccess.DENIED
            null -> WriteAccess.UNKNOWN
        }
    }

    override val previewsMarkdown = true

    override suspend fun renderMarkdown(
        project: Project,
        markdown: String,
    ): String {
        val repo = detect(project) ?: throw GitHubApiException(IssueHubBundle["write.noRepository"])
        val (client, token) = session(repo)
        return try {
            client.renderMarkdown(repo, token, markdown)
        } catch (e: GitHubApiException) {
            throw e.asProviderFailure(hasToken = !token.isNullOrBlank())
        }
    }

    /**
     * `HOST/owner/name/blob/<commit>/<path>#L<a>-L<b>`. A commit, not a branch, so the link keeps
     * pointing at these lines after the file changes.
     */
    override fun permalink(
        project: Project,
        remoteUrls: List<String>,
        commit: String,
        path: String,
        lines: IntRange,
    ): String? =
        blobUrl(
            remoteUrls,
            IssueHubAccounts.getInstance().accountsFor(identifier).map { it.serverUrl },
            commit,
            path,
            lines,
        )

    override suspend fun addComment(
        project: Project,
        issue: Issue,
        body: String,
    ): IssueTimelineItem.Comment =
        write(project, issue) { repo, client, token ->
            client.addComment(repo, token, issue.id, body).toTimelineItem() as? IssueTimelineItem.Comment
                ?: throw WriteOutcomeUnknownException(repo.host, "GitHub's answer didn't describe the comment.")
        }

    override suspend fun setState(
        project: Project,
        issue: Issue,
        change: IssueStateChange,
    ): IssueUpdate =
        write(project, issue) { repo, client, token ->
            client.setState(repo, token, issue.id, change).toUpdate(issue, currentLogin(repo))
        }

    override suspend fun updateFields(
        project: Project,
        issue: Issue,
        change: IssueFieldsChange,
    ): IssueUpdate =
        write(project, issue) { repo, client, token ->
            client
                .updateFields(repo, token, issue.id, change)
                .toUpdate(issue, currentLogin(repo))
                .let { it.copy(ignoredFields = change.ignoredIn(it.issue)) }
        }

    override suspend fun createIssue(
        project: Project,
        draft: IssueDraft,
    ): IssueUpdate =
        write(project, issue = null) { repo, client, token ->
            val created = client.createIssue(repo, token, draft).toIssue()
            IssueUpdate(created, ignoredFields = draft.requestedFields().ignoredIn(created))
        }

    /**
     * Runs a change against the project's repository, with failures in the terms the UI knows.
     *
     * [issue] is the one being changed, or null for a new one. Its tab may have been opened before
     * the project was pointed at another repository, where the same number is a different issue, so
     * it has to be in the repository about to be written to.
     */
    private suspend fun <T> write(
        project: Project,
        issue: Issue?,
        action: suspend (RepoCoordinates, GitHubClient, String) -> T,
    ): T {
        val repo = detect(project) ?: throw GitHubApiException(IssueHubBundle["write.noRepository"])
        if (issue != null && !issue.isIn(repo)) throw GitHubApiException(IssueHubBundle["write.otherRepository", repo])
        val (client, token, account) = session(repo)
        if (account == null || token.isNullOrBlank()) {
            throw AuthenticationRequiredException(AuthenticationRequiredException.Reason.MISSING, IssueHubBundle["write.noAccount"])
        }
        return try {
            action(repo, client, token)
        } catch (e: GitHubApiException) {
            if (e.blamesToken) {
                refusedWrites += account.id to repo
                throw WriteForbiddenException(IssueHubBundle["write.forbidden", repo], permissionsPageUrl(account.serverUrl), e)
            }
            throw e.asProviderFailure(hasToken = true)
        }
    }

    /**
     * Saves what the latest answer said about the token's scopes. An account added without
     * checking its token learns it this way, and so does one whose scopes were edited on GitHub since.
     */
    private fun rememberWriteAccess(session: Session) {
        val account = session.account ?: return
        val token = session.token ?: return
        val canWrite = canWriteIssues(token, session.client.grantedScopes(token)) ?: return
        if (canWrite != account.canWriteIssues) {
            IssueHubAccounts.getInstance().update(account.copy(canWriteIssues = canWrite))
        }
    }

    private fun accountOn(repo: RepoCoordinates): IssueHubAccount? =
        accountFor(repo, IssueHubAccounts.getInstance().accountsFor(identifier))

    /** Who reads and writes [repo], once their token has been checked. */
    private fun currentLogin(repo: RepoCoordinates): String? = accountOn(repo)?.login?.takeIf { it.isNotBlank() }

    /**
     * Accepts `owner/name`, `HOST/owner/name` or a repository URL, on github.com or on an Enterprise
     * host there is an account for: without one there is no telling which API root the host serves.
     */
    override fun checkRepository(repository: String): String? {
        val hosts = knownHosts()
        if (RepoDetector.parseRepository(repository, hosts) != null) return null
        val host = RepoDetector.hostOf(repository)
        return if (host != null && host != RepoDetector.GITHUB_HOST && host !in hosts) {
            IssueHubBundle["settings.repository.github.unknownHost", host]
        } else {
            IssueHubBundle["settings.repository.github.invalid"]
        }
    }

    /**
     * The project's repository: the one the user named for it, otherwise the one its git remote
     * points at, on github.com or on any Enterprise host the user has an account for.
     *
     * A named repository that no longer parses (its Enterprise account was removed since) falls back
     * to detection rather than leaving the project with no issues at all.
     */
    private fun detect(project: Project): RepoCoordinates? {
        val hosts = knownHosts()
        val override = IssueHubProjectSettings.getInstance(project).repositoryOverride
        val named = override?.let { RepoDetector.parseRepository(it, hosts) }
        if (override != null && named == null) {
            thisLogger().info("Ignoring repository override '$override'; falling back to the git remote")
        }
        return named ?: RepoDetector.detect(project, hosts)
    }

    private fun knownHosts(): Set<String> =
        IssueHubAccounts
            .getInstance()
            .accountsFor(identifier)
            .mapNotNull { webHost(it.serverUrl) }
            .toSet()

    /**
     * The client and token to work through for [repo]: the account on the repository's own server,
     * or an unauthenticated client against github.com when there is none.
     *
     * Public repositories answer without a token, at a much lower rate limit, which is why the
     * absence of an account isn't an error here. An Enterprise repository always has an account,
     * since that account is the only reason its remote was recognised.
     */
    private fun session(repo: RepoCoordinates): Session {
        val accounts = IssueHubAccounts.getInstance()
        val account =
            accountFor(repo, accounts.accountsFor(identifier))
                ?: if (repo.host == RepoDetector.GITHUB_HOST) accounts.adoptLegacyToken(identifier, defaultServerUrl) else null
        return Session(client(account?.serverUrl ?: defaultServerUrl), account?.let { accounts.token(it) }, account)
    }

    private data class Session(
        val client: GitHubClient,
        val token: String?,
        val account: IssueHubAccount?,
    )

    private fun client(serverUrl: String): GitHubClient = clients.getOrPut(serverUrl) { GitHubClient(serverUrl) }

    companion object {
        const val PROVIDER_IDENTIFIER = "github"

        const val DEFAULT_SERVER_URL = "https://api.github.com"

        /** Where the permissions of fine-grained tokens are changed. */
        internal fun permissionsPageUrl(serverUrl: String): String = "${webUrl(serverUrl)}/settings/personal-access-tokens"

        /** Either spelling lets a token read project boards; `read:project` is the one to ask for. */
        private val PROJECT_SCOPES = listOf("read:project", "project")

        /**
         * The account that lives on [repo]'s server. Matching by host keeps a github.com token from
         * being sent to an Enterprise install, and the other way round.
         */
        internal fun accountFor(
            repo: RepoCoordinates,
            accounts: List<IssueHubAccount>,
        ): IssueHubAccount? = accounts.firstOrNull { webHost(it.serverUrl) == repo.host }

        /**
         * The page showing [lines] of [path] at [commit] in the first of [remoteUrls] on GitHub, or on
         * one of the Enterprise servers in [serverUrls]; null when none of them is.
         */
        internal fun blobUrl(
            remoteUrls: List<String>,
            serverUrls: List<String>,
            commit: String,
            path: String,
            lines: IntRange,
        ): String? {
            val hosts = serverUrls.mapNotNull { webHost(it) }.toSet()
            val repo = remoteUrls.firstNotNullOfOrNull { RepoDetector.parseGitHubUrl(it, hosts) } ?: return null
            // The scheme and any port come from the account's server; github.com has none.
            val site = serverUrls.map { webUrl(it) }.firstOrNull { webHost(it) == repo.host } ?: "https://${repo.host}"
            val encodedPath =
                path.split('/').joinToString("/") { URLEncoder.encode(it, StandardCharsets.UTF_8).replace("+", "%20") }
            val anchor = if (lines.first == lines.last) "L${lines.first}" else "L${lines.first}-L${lines.last}"
            return "$site/${repo.owner}/${repo.name}/blob/$commit/$encodedPath#$anchor"
        }

        /** The host a remote URL would name for [serverUrl]: `github.com` for `api.github.com`. */
        internal fun webHost(serverUrl: String): String? = runCatching { URI(webUrl(serverUrl)).host?.lowercase() }.getOrNull()

        /**
         * The site behind an API root: `api.github.com` is served from `github.com`, and an
         * Enterprise install puts its API under `HOST/api/v3` and its pages at `HOST`.
         */
        internal fun webUrl(serverUrl: String): String =
            serverUrl
                .removeSuffix("/")
                .removeSuffix("/api/v3")
                .replace("://api.", "://")
    }
}
