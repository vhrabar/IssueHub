# Contributing to IssueHub

Thanks for helping out. This page covers building the plugin, how the code is laid out, and how to add
support for another issue tracker.

## Building and running

You need JDK 21. The Gradle wrapper fetches everything else.

| Command | What it does |
|---------|--------------|
| `./gradlew runIde` | Starts a sandbox IDE with the plugin installed |
| `./gradlew test` | Runs the unit and platform tests |
| `./gradlew spotlessApply` | Formats Kotlin and Gradle files with ktlint |
| `./gradlew check` | Tests plus `spotlessCheck`, the same as CI |
| `./gradlew verifyPlugin` | Runs the IntelliJ Plugin Verifier against the supported IDE versions |

CI runs these checks and Qodana on every pull request. The verifier fails the build
on any internal or deprecated platform API, so run it locally before opening a PR that touches
platform calls.

## Pull requests

- Open pull requests against `dev`.
- Write commit messages as [Conventional Commits](https://www.conventionalcommits.org) ending with the issue
  number, for example `feat: add created-by-me filter to author dropdown #52`.
- Add a line under `## [Unreleased]` in [CHANGELOG.md](CHANGELOG.md) for every user-visible change, written
  for users of the plugin: say what they will see.
- Turn on the repository's git hooks once per clone with `git config core.hooksPath .githooks`. They check
  formatting and the commit message before each commit; `git commit --no-verify` skips them.

## How the code is laid out

```
model/       Provider-neutral types: Issue, IssueDetail, IssueQuery, IssuePage, IssueFilterOptions
provider/    The IssueProvider and IdeAccountImporter extension points, and the exceptions the UI understands
provider/github/   The GitHub implementation: REST and GraphQL client, DTOs, remote detection
toolWindow/  The issue list, filter bar and the parts of the issue view
editor/      Opens an issue as an editor tab
settings/    Accounts (stored in PasswordSafe), the settings pages and per-project repository override
```

The rule that keeps this extensible: **nothing outside a provider's own package may use that provider's
types.** The tool window, editor and settings work only with `model/` and the `IssueProvider` interface.

## Adding an issue tracker

A tracker is an implementation of
[`IssueProvider`](src/main/kotlin/com/github/vhrabar/issuehub/provider/IssueProvider.kt), registered as an
extension. The GitHub provider in `provider/github/` is the full example.

### 1. Implement `IssueProvider`

| Member | Purpose |
|--------|---------|
| `identifier` | A stable ID such as `"gitlab"`. Accounts are stored under it, so never change it once released. |
| `displayName` | The name shown in the UI, such as "GitLab". |
| `isApplicable(project)` | Whether this provider can serve the project, usually by looking at its git remotes. Keep it cheap: it runs whenever the tool window refreshes. |
| `sourceLabel(project)` | A readable name for where the issues come from, such as `owner/name`. It is used as the tool window tab name and tooltip. |
| `fetchIssues(project, query)` | One page of issues for an `IssueQuery`. |

Those five are required. Every other member has a default that turns its feature off, such as token checks,
filter dropdown values or the issue tab's timeline. Override them as your tracker allows; the comments in
`IssueProvider.kt` say what each one enables.

### 2. Register it

In your `plugin.xml`, or in IssueHub's own `src/main/resources/META-INF/plugin.xml` when the provider is
contributed here:

```xml
<extensions defaultExtensionNs="com.github.vhrabar.issuehub">
    <issueProvider implementation="com.example.GitLabIssueProvider"/>
</extensions>
```

The extension point is dynamic, so the plugin can be loaded and unloaded without a restart. Don't keep
state in top-level or `companion object` properties that would outlive the extension. A per-instance cache,
like `GitHubIssueProvider`'s map of clients, is fine.

If the IDE already holds accounts for your tracker, also register an
[`IdeAccountImporter`](src/main/kotlin/com/github/vhrabar/issuehub/provider/IdeAccountImporter.kt). Do this in a
separate config file that loads only when the plugin holding those accounts is installed. See
`issuehub-withGitHubPlugin.xml`.

### 3. What the UI expects from a provider

- **Run blocking work off the calling thread.** The `fetch…` functions are `suspend` and are called from a
  background thread. Do network I/O on `Dispatchers.IO`, never on the EDT.
- **`IssuePage.hasMore` comes from the tracker.** Don't work it out by comparing the page size, because a
  provider may drop entries after fetching (GitHub's list also returns pull requests, which are removed).
  Fill in `totalCount` when the tracker reports it, and the list footer will show "N of M".
- **`IssueQuery.page` is 1-based**, and each page holds up to `IssueQuery.limit` issues. A new query always
  starts at page 1.
- **`Issue.displayNumber` is a string**, so keys like `PROJ-42` work. `Issue.id` must be unique and stable
  within one source. The list uses it to keep the selection when rows are reloaded.
- **Throw the shared exceptions** from `provider/` to get the matching UI state:

  | Throw | The user sees |
  |-------|---------------|
  | `AuthenticationRequiredException(MISSING)` | A request to add an account, with a link to the accounts page |
  | `AuthenticationRequiredException(REJECTED)` | A notice that the saved token was refused, with the same link |
  | `RateLimitedException(resetAt, authenticated)` | The time the limit resets, plus a hint to add an account when `authenticated` is false |
  | `NetworkUnavailableException(OFFLINE / TIMEOUT, server)` | "Can't reach &lt;server&gt;" or "&lt;server&gt; didn't answer in time", with **Retry** |
  | anything else | the exception's message as-is, so make it readable |

  Rate-limit and network failures keep the rows that are already on screen. An authentication failure clears
  them.
- **Degrade instead of failing.** Return empty lists from `fetchFilterOptions` for anything the token can't
  read, and `null` fields in `IssueDetail` for sections you can't fill. The UI hides or labels them rather than
  showing an error.

### 4. Accounts and tokens

Accounts are application-level and shared by every project. Read them with
`IssueHubAccounts.getInstance().accountsFor(identifier)`, and get an account's token with `token(account)` on the
same instance.
Tokens live only in the IDE's `PasswordSafe`. Never write one to settings XML, a log or a file.

### 5. Testing a provider

- Test the HTTP client against a local `com.sun.net.httpserver.HttpServer` instead of the real tracker.
  `GitHubConditionalRequestTest` shows the pattern: start a server on port 0, point the client's base URL at
  it, then check the request it received and how the client handled the response.
- Decode at least one real captured API response in a DTO test, so the serialization annotations stay
  honest.

## Reporting bugs and security issues

Open an issue with the IDE version, the IssueHub version and what you expected to happen. For security
problems, follow [SECURITY.md](SECURITY.md) instead of opening a public issue.
