# IssueHub 0.4.0 — per-commit implementation plan (drafted 2026-12-17)

Scope: the six open issues in milestone **0.4.0**, #65–#70. Base: `dev` @ `7eead15` (0.3.0).

## Order

| PR | Issue | Commits | Needs |
|---|---|---|---|
| 1 | #65 Write capability in the provider abstraction | 1–5 | – |
| 2 | #66 Token scope detection for writes | 6–8 | #65 |
| 3 | #67 Comment on an issue | 9–11 | #66 |
| 4 | #68 Close / reopen | 12–13 | #67 (the "with comment" half) |
| 5 | #69 Edit labels, assignees and milestone | 14–15 | #66 |
| 6 | #70 Create issue | 16–17 | #69 (shared pickers) |
| 7 | Release | 18–19 | all |

One PR per issue, against `dev`. Every commit must pass `./gradlew check` on its own. The commits that
users notice (6, 7, 10–13, 15–17) each add their own line under `[Unreleased]` in `CHANGELOG.md`.

## Decisions (confirmed 2026-12-17)

1. **Use `PATCH /issues/{n}` for labels and assignees too** (commit 4). #69 asks for labels `PUT` and
   assignees `POST`/`DELETE`, but also for one request per section. Adding one assignee and removing
   another would take two, and the label `PUT` returns only labels, not the issue. `PATCH` replaces
   either set in one request and returns the whole issue. The cost: an assignee someone else added since
   the tab loaded is overwritten. The label `PUT` has the same problem.
2. **Render the preview on GitHub through `POST /markdown`** (commit 11). It matches the posted comment,
   including `#123` links, and adds no dependency. The cost: preview needs a connection and one request.
3. **Offer "Create Issue from Selection" only when the IDE's Git plugin is enabled** (commit 17). It
   needs the file's commit and repository root, which `RepoDetector` can't supply. #75 will need the
   same optional dependency.

## Findings that shape the plan

- **`GitHubClient.send` retries everything** on a timeout or 502/503/504. Its comment says this is safe
  because every request only reads. Writes break that, so this changes first.
- **GitHub silently drops label and assignee changes** from users without push access: the request
  succeeds and nothing changes. The writer has to compare the answer with what it asked for, or #66's
  "never fails a write silently" isn't met.
- **An open tab can write to the wrong repository.** `GitHubIssueProvider` looks the repository up again
  on every call. If the repository setting changes while a tab is open, `#12` would go to the new
  repository's #12. Writes must check `issue.url` first.
- **Closing a listed issue makes "Load more" skip one.** Rows on GitHub shift up a place, so the next
  page starts one too late.
- **`IssueFileEditor.dispose()` calls `panel.dispose()` directly.** A message-bus connection parented to
  the panel would leak, because `Disposer` never hears about it.
- **Token verification isn't stored.** The accounts page forgets scopes once settings are applied, so
  write access needs a saved field.

---

## PR 1 — #65 Write capability (`feature/issue-writer-65`)

### 1. `refactor: make retrying a request the caller's choice #65`
- `GitHubClient.kt`: `send(request, retry: Boolean)`. `getResponse` and the GraphQL `post` pass `true`.
  Rename `post` to `postQuery` and correct the "every request here only reads" comment.
- `GitHubIssueProvider.kt`: move the rate-limit/authentication translation out of `fetchIssues` into a
  helper that writes can share.
- No behaviour change; the existing tests cover it.

### 2. `feat: add an optional IssueWriter next to IssueProvider #65`
- New `provider/IssueWriter.kt`, found with `provider as? IssueWriter`:

  ```kotlin
  interface IssueWriter {
      /** Called on the EDT: answer from local state. */
      fun canWrite(project: Project): WriteAccess            // ALLOWED, UNKNOWN, DENIED
      suspend fun addComment(project: Project, issue: Issue, body: String): IssueTimelineItem.Comment
      suspend fun setState(project: Project, issue: Issue, change: IssueStateChange): IssueUpdate
      suspend fun updateFields(project: Project, issue: Issue, change: IssueFieldsChange): IssueUpdate
      suspend fun createIssue(project: Project, draft: IssueDraft): IssueUpdate
  }
  ```
- New `model/IssueWrite.kt`:
  - `IssueStateChange`: `Close(COMPLETED | NOT_PLANNED)` or `Reopen`.
  - `IssueFieldsChange`: null means "leave alone"; clearing the milestone is its own value.
  - `IssueDraft`: title, body, labels, assignees, milestone.
  - `IssueUpdate(issue, events, ignoredFields)`: `events` are the new timeline entries and
    `ignoredFields` is what the tracker dropped.
- New `provider/WriteOutcomeUnknownException.kt`, with a `describeFailure` branch: "GitHub didn't
  confirm. Check the issue before trying again."
- **Tests:** a provider without `IssueWriter` still works; failure text.

### 3. `feat: add REST write requests to GitHubClient #65`
- One private `write(method, uri, token, body, accept)` for `POST`/`PATCH`/`PUT`/`DELETE`, never retried.
- Map failures by whether the request could have arrived:
  - couldn't connect (connect timeout, refused, unresolved host) → `NetworkUnavailableException`
  - any later timeout or dropped connection, or 502/503/504 → `WriteOutcomeUnknownException`
- Include GitHub's own `message` in write errors. Today's 422 text talks about a search query.
- `ConditionalCache.removeIf(predicate)`: after a write, or an unknown outcome, drop the issue, its
  timeline, the repository's issue lists and searches, for every token.
- `addComment`, `updateIssue` and `createIssue`, with `ACCEPT_FULL` so `body_html` comes back.
- **Tests** (`GitHubWriteRequestTest`, local `HttpServer`): method, path and JSON, including an explicit
  `"milestone": null`; a 503 and a read timeout each send exactly one request; affected cache entries go
  and others stay.

### 4. `feat: write issues through the GitHub provider #65`
- `GitHubIssueProvider : IssueProvider, IssueWriter`. `canWrite` is `DENIED` without an account,
  otherwise `UNKNOWN` until commit 6.
- Refuse a write when `issue.url` isn't in the detected repository (host, owner and name, ignoring case).
- Fill `ignoredFields` by comparing the answer with the request.
- Build `events` from the difference between the old and new issue, since `PATCH` returns no timeline
  entries. The next refresh replaces them with GitHub's own.
- **Tests:** repository guard, ignored fields, derived events.

### 5. `feat: show written issues in the list and open tabs without reloading #65`
- New project-level `Topic` in `toolWindow/IssueChangeListener.kt`: `issueChanged(update)`,
  `issueCreated(issue)`.
- `IssueQuery.accepts(issue): Boolean?`, null when a text search makes it undecidable.
- **Tool window:** replace the row, or remove it if it no longer matches, and update `lastResult` and
  `totalCount` to match. After a removal with more pages left, set `nextPage` to the last loaded page;
  `loadMore` already drops duplicates. If a refresh is in flight, start a new one.
- **Issue tab:** keep the loaded `IssueDetail` in a field and apply updates to it.
- **Editor:** `IssueVirtualFile.issue` becomes mutable so the tab icon follows the state
  (`updateFilePresentation`). `open` matches on `url` as well as `id`.
  `IssueFileEditor.dispose()` goes through `Disposer`.
- **Tests:** `accepts` per filter; snapshot replace/remove, including the next page after a removal.

---

## PR 2 — #66 Token scope detection (`feature/write-access-66`)

### 6. `feat: show whether an account can write issues #66`
- `AccountVerification.canWriteIssues: Boolean? = null`, added last. GitHub: `repo` or `public_repo` →
  true, other classic scopes → false, no scopes header → null.
- Save it on `AccountEntry` / `IssueHubAccount`. For accounts saved by 0.3.0, fill it in from the
  `X-OAuth-Scopes` header of the next response.
- `canWrite` maps true/false/null to `ALLOWED`/`DENIED`/`UNKNOWN`.
- Accounts page: **Read-only**, **Read & write** or **Write access is checked on first write**.
- **Tests:** scope mapping; stored value survives a round trip; old entries load as unknown.

### 7. `feat: explain a refused write and stop offering writes #66`
- New `WriteForbiddenException(message, tokenPageUrl)`.
- Only a 403 that blames the token ("Resource not accessible by personal access token") turns writes off.
  A locked issue or archived repository is also a 403, but it just shows its message.
- Remember the refusal per account **and** repository until the IDE restarts, since fine-grained tokens
  are granted per repository. `canWrite` then returns `DENIED`, and open tabs are told through the topic.
- The link opens `/settings/personal-access-tokens` on the account's server.
- **Tests:** token 403 vs locked 403 vs rate limit; a refusal on one repository leaves others alone.

### 8. `docs: state the permission writing needs #66`
- README: add a write row to the token table (fine-grained **Issues: Read and write**; classic `repo`, or
  `public_repo` for public repositories) and replace "it never needs write access".
- Update `settings.github.tokenHint`, which only mentions read access.

---

## PR 3 — #67 Comment (`feature/comment-67`)

### 9. `refactor: move the issue HTML pane out of IssueThreadPanel #67`
- `CardContentPane` becomes its own file so the preview can use it. No behaviour change.

### 10. `feat: comment on an issue from its tab #67`
- New `toolWindow/IssueCommentBox.kt`, docked below the thread's scroll pane. It can't go inside
  `IssueThreadPanel`, whose `show()` removes every child.
- Ctrl/Cmd+Enter submits. The button and text area are disabled while sending, so it can't post twice.
- New project service `IssueDrafts`: in-memory text per `issue.url`, saved on every edit and cleared only
  after success. A failed post keeps its text even if the tab was closed.
- On success: add the returned comment to the thread, raise `commentCount`, publish `issueChanged`.
- On failure: keep the text and show the error inline, with the token link for `WriteForbiddenException`.
- Hidden when the provider has no `IssueWriter` or `canWrite` is `DENIED`.
- **Tests:** draft kept on failure and cleared on success; drafts separate per issue; blank text not sent.

### 11. `feat: preview a comment before posting it #67`
- `IssueWriter.renderMarkdown(project, text): String? = null`; GitHub uses `/markdown` in `gfm` mode with
  the repository as context. It only reads, so it may retry.
- Write/Preview toggle, hidden when the provider returns null. A failed preview leaves the text alone.
- **Tests:** request body; toggling keeps the text.

---

## PR 4 — #68 Close / reopen (`feature/close-reopen-68`)

### 12. `feat: close and reopen an issue from its tab #68`
- `JBOptionButton` beside the comment button: **Close as completed** by default, **Close as not planned**
  in the menu, **Reopen** when closed.
- Send `state` with `state_reason`, then publish `issueChanged`. Commit 5 updates the row, header and icon.
- **Tests:** request body for each action; a closed issue leaves an Open list and stays in an All list.

### 13. `feat: close an issue with a comment #68`
- **Close with comment**, enabled when the box has text: post the comment, then close.
- If the comment posts but closing fails, clear the draft and say only the close failed, so that trying
  again doesn't repeat the comment. If the comment fails, don't close.
- **Tests:** both partial failures.

---

## PR 5 — #69 Edit fields (`feature/edit-fields-69`)

### 14. `refactor: share filter options and checklist popups #69`
- Move `providerOptions` from the tool window panel to a project service the issue tab can read.
- Extract the `toggle` and `popup` helpers from `IssueFilterBar` for reuse. No behaviour change.

### 15. `feat: edit labels, assignees and milestone from the sidebar #69`
- **Edit** link in those three section headings: checklists for labels and assignees, single choice with
  **No milestone** for the milestone.
- Offer the provider's values plus whatever the issue already has, so a value missing from the loaded
  list (only the first 100 are read) isn't lost on save.
- Collect ticks locally and send one `updateFields` when the popup closes, or nothing if unchanged.
- Disable the link while the tab loads or a change is being sent. On failure, return to the old values.
- For `ignoredFields`: "GitHub didn't change the labels. This needs triage or push access."
- **Tests:** selection → `IssueFieldsChange`, including unchanged → null and clearing every label.

---

## PR 6 — #70 Create issue (`feature/create-issue-70`)

### 16. `feat: create an issue from the tool window #70`
- **New Issue** button and `toolWindow/NewIssueDialog.kt`: required title, Markdown body with the
  preview from commit 11, and the pickers from commit 15.
- The dialog stays open until GitHub answers, so a failure keeps everything typed. After an unknown
  outcome it says to check the list before trying again.
- On success: open the tab and publish `issueCreated`. Add the row only if `accepts` is true, at the end
  the sort order puts new issues; otherwise leave it to the next refresh.
- Report `ignoredFields` in the new tab.
- **Tests:** title validation; draft → JSON; row placement per sort and filter.

### 17. `feat: create an issue from the selected code #70`
- `build.gradle.kts`: `bundledPlugin("Git4Idea")`. `plugin.xml`: optional dependency with
  `issuehub-withGit.xml`, which registers the editor popup action.
- `IssueWriter.permalink(project, remoteUrls, commit, path, lines): String? = null`. Use the **file's**
  git remote rather than the repository override: a fork's code isn't in the upstream repository.
- Prefill the permalink and a fenced snippet, with a fence longer than any backtick run in the code.
- A selection ending at column 0 doesn't include that last line.
- Warn in the dialog if the file has uncommitted changes (lines may be off) or the commit isn't on a
  remote branch (the link won't open until it is pushed).
- Run `./gradlew verifyPlugin` here: new platform API, and internal use fails the build.
- **Tests:** permalink for github.com, Enterprise and paths with spaces; line range; fence length.

---

## PR 7 — Release (`release/0.4.0`)

### 18. `docs: describe commenting, editing and creating issues`
- README description, usage steps and screenshots.

### 19. `chore: bump version to 0.4.0`
- `gradle.properties`. The changelog promotion follows the release, as for 0.3.0 (`6e85e60`).

**Manual check in `runIde` before releasing,** on a scratch repository:

| Token | Expect |
|---|---|
| none | no write controls |
| classic, `read:project` only | no write controls |
| classic, `repo` | every write works and matches GitHub |
| fine-grained, Issues read-only | first write explains itself, then controls go |
| fine-grained, Issues read and write | every write works |
| `repo` token, public repository without push access | comment works; dropped fields are reported on create |

Also drop the network mid-comment (draft kept, nothing posted twice) and change the repository setting
with a tab open (write refused).

## Out of scope

Documentation on adding providers; editing titles, descriptions or existing comments; closing as duplicate; GitHub's newer issue status and
type fields; everything in Backlog (#71–#75).
