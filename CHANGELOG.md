<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# IssueHub Changelog

## [Unreleased]

## [0.4.0] - 2026-12-18

### Added

- Comment on an issue from its tab, in a box under the thread. "Comment" or Ctrl+Enter (Cmd+Enter on macOS) posts it, and it shows up in the thread straight away. If posting fails, the text stays in the box with the reason next to it, and an unsent comment is still there after closing and reopening the tab. Drafts are kept in memory only, so they don't survive restarting the IDE. The box doesn't show for a read-only account.
- Preview next to Write in the comment box shows the comment as GitHub will render it, links to issues and people included. It asks GitHub to render it, so it needs a connection.
- "Close as completed", "Close as not planned" and "Reopen" next to the comment button. The tab, its icon and the issue list follow straight away, so a closed issue leaves a list of open ones. "Close with comment" posts what is in the box first; if the comment goes through and closing doesn't, the box is cleared and only the close is left to try again.
- "Edit" in the sidebar's Assignees, Labels and Milestone headings. Tick what the issue should have and it is saved when the popup closes, in one request, or not at all if nothing changed. The sidebar and the issue list follow straight away. GitHub ignores these changes from someone without triage or push access instead of refusing them, so the sidebar says when that happened.
- "New Issue…" in the tool window files an issue with a title, a Markdown description with the same preview as comments, and labels, assignees and a milestone. The dialog stays open until GitHub answers, so a failure keeps everything typed. The new issue opens in a tab, and joins the list when it matches the filters.
- "Create Issue from Selection…" in the editor's context menu starts a new issue with a link to the selected lines at the current commit, and the code itself. The link uses the file's own git remote, so code in a fork links to the fork. The dialog warns when the file has uncommitted changes, or when the commit isn't pushed yet. It needs the IDE's Git plugin, which is enabled by default.
- "Edit" next to an issue's title in its tab renames it. Enter saves and Escape cancels. The tab, the issue list and the thread, which gains a "changed the title" entry, follow straight away. If GitHub refuses, the new title stays in the field with the reason under it.
- The accounts page shows whether each account is "Read-only" or "Read & write". GitHub doesn't say for fine-grained tokens, so those show "Write access is checked on first write".

### Fixed

- Accounts are kept when the IDE restarts. Before, the list of accounts was never written to disk, so accounts have to be added once more after updating.
- Saved accounts no longer show "not verified yet" on the accounts page when they have been verified.

## [0.3.0] - 2026-12-14

### Added

- The issue list loads a page at a time instead of stopping at the first 50. A footer under the list shows how many issues are loaded, out of how many match when GitHub reports a total, and a **Load more** link fetches the next page. Issues filed in the meantime don't show up twice, and if a page fails to load, the rows already shown stay and the footer offers **Retry**.
- When GitHub's rate limit is reached, the tool window says so and shows the time it resets, instead of a raw error. Without an account, it explains that anonymous requests are limited to 60 an hour and links to the accounts page.
- When GitHub can't be reached, because the network is down, the host doesn't resolve or the server doesn't answer in time, the tool window names the server and offers **Retry** instead of showing a raw connection error. An open issue keeps showing what the list already knew about it, with the same notice and a **Retry** link above it.
- A request that times out, or that GitHub answers with 502, 503 or 504, is sent once again after a two-second delay before an error is shown.
- **Assigned to me** in the **Assignee** dropdown and **Created by me** in the **Author** dropdown, offered when the account reading the repository has a known login.
- **Number** in the **Sort** dropdown. GitHub can't sort by number, so this uses creation order, which only differs for issues transferred in from another repository.
- The issue list stays on screen while it reloads, and the footer shows when it was last updated. If the reload fails because GitHub can't be reached or the rate limit is hit, the rows stay, with the reason and **Retry** above them. The last result is kept in memory only, so it doesn't survive restarting the IDE.
- **Refresh the issue list automatically** under **Settings | Tools | IssueHub**, off by default, every 5, 15 or 30 minutes for all projects. It only runs while the tool window is visible and only the first page is loaded, waits out a rate limit, and keeps your selection and scroll position.

### Changed

- Every read from GitHub asks whether the answer changed since the last time, so refreshing an issue list or reopening an issue that hasn't changed no longer counts against the rate limit, and the list isn't redrawn. These earlier answers are kept in memory only, per account.

## [0.2.1] - 2026-11-04

### Fixed

- Importing an account from the IDE's GitHub settings no longer relies on the GitHub plugin's internal API, which IntelliJ IDEA 2026.3 flags as incompatible.

## [0.2.0] - 2026-10-10

### Added

- GitHub Enterprise repositories are detected from the project's git remote, as long as an account is set up for that server. SSH, HTTPS and `ssh://` remotes with a port are all recognised.
- **Settings | Tools | IssueHub | Repository** names the repository a project reads issues from, for when the git remote points elsewhere, such as a fork whose issues live upstream. It takes `owner/name`, `host/owner/name` for an Enterprise server, or a pasted repository URL, and is kept per project without being shared through version control. When no repository is detected, the tool window links straight to it.

### Changed

- Each repository is read with the account on its own server, so a github.com project and an Enterprise one use their own tokens. Before, every project used whichever GitHub account was added first.
- When GitHub won't serve the issue list without an account, the tool window says so and links straight to the accounts page instead of showing a raw error. A private repository opened with no account set up asks for one, and a saved token that GitHub now refuses, expired or revoked, is called out as such. The list reloads when you come back from the accounts page.

## [0.1.1] - 2026-09-02

### Added

- **Settings | Tools | IssueHub** accounts page, with one section per provider listing the accounts stored for it, an **Add Account…** dialog and a **Remove** action. Accounts are application-level, so they are shared by every project.
- Several accounts at once, each keyed to its own server and login, so a work GitHub Enterprise host can sit next to github.com.
- **Use an Account from the IDE…**, which offers the GitHub accounts already signed in under *Settings | Version Control | GitHub* instead of requiring a special token. The IDE's GitHub plugin is an optional dependency, so IssueHub can work without it.
- Tokens are checked against the server when added: the page shows who the token belongs to, the scopes it carries, and warns when `read:project` is missing rather than rejecting the account. Fine-grained tokens, whose scopes GitHub doesn't publish, are reported as such rather than as having none.
- **Create a token on the server…** link that opens GitHub's token page pre-filled with the scopes IssueHub asks for, plus a hint on what a token needs to carry.
- Sidebar down the right of an issue, in the order GitHub's own page uses: assignees, labels, projects, milestone and development. It shows what the list row already knows while the rest is fetched, and sits on a splitter whose position the IDE remembers.
- The **Projects** section lists each board the issue sits on together with the fields that board keeps for it — status, size, estimate, start and target dates, iteration — whatever the board's owner named them.
- The **Development** section lists the pull requests and branches opened for the issue, distinguishing draft, open, merged and closed.
- GitHub GraphQL support behind the two sections REST can't serve, including Enterprise hosts (`HOST/api/graphql` alongside the REST root at `HOST/api/v3`).

### Changed

- The tool window's **Add Token…** placeholder is gone; a **Settings…** button opens the accounts page and the list reloads on the way back.
- Tokens are stored per account rather than per provider. A token saved by an earlier version is adopted into an account on first use.
- An issue carries all of its assignees instead of just one; single-line views still show the first.
- Labels, assignee and milestone moved out of the issue header's chip row and into the sidebar.
- A section the provider couldn't read says so, instead of being shown as empty; a token without `read:project` scope is warned about.

### Compatibility

- Verified against IntelliJ Platform 2025.3 through 2026.2rc
- No internal, deprecated or scheduled-for-removal platform API is used any longer.

## [0.1.0] - 2026-09-02 [YANKED]

- Withdrawn. The upload was rejected by the JetBrains Marketplace over the plugin's use of internal and deprecated platform API.

## [0.0.4] - 2026-08-04

### Added

- Search field above the issue list that matches issue titles and bodies as you type.
- Filter dropdowns for state, author, assignee (including *Unassigned*), labels and milestone (including *No milestone*), plus a **Reset** action.
- Sorting by creation date, last update or comment count, ascending or descending.
- Issue detail view opened in the editor area as its own tab, with the title, metadata and the rendered description, plus **Refresh** and **Open on GitHub** actions. Being an editor, it takes the full window width and can be split next to your code.
- The issue tab now shows the full history below the description: comments (rendered, and marked when edited) alongside closes, reopens, label, assignee and milestone changes, title edits, and references from other issues and commits.
- The history reads as a thread of cards, one per run of activity by the same account, with that account's avatar and name down the left and what they did to the right of it. Every entry carries an icon for its kind, and label changes show the label's own colour.

### Changed

- Double-clicking an issue now opens it in the editor instead of the browser; **Open on GitHub** in the issue tab still takes you to GitHub.

### Known limitations

- Token entry is still a temporary placeholder; there is no dedicated settings/configuration UI yet.
- GitHub is the only supported provider.
- The list shows at most 50 issues per query; there is no pagination.
- An issue's history is read up to 500 entries; anything past that is not shown.
- The author and assignee dropdowns offer repository collaborators plus anyone seen on the loaded issues; the full list needs a token with push access.

### Compatibility

- Verified against IntelliJ Platform 2025.3 through 2026.3rc

## [0.0.3] - 2026-07-24

### Added

- Issue rows now show the author, creation date, labels and open/closed state instead of just the title.
- Real user avatars for issue authors and assignees, downloaded in the background with generated initials shown until the picture arrives.
- Label tooltips with colour swatches matching the label colours configured on GitHub.
- Dedicated IssueHub tool window icons for the light and dark themes.

### Changed

- The tool window header shows the **IssueHub** title instead of the generic tool window ID label.
- Rows ellipsize to the panel width, so the horizontal scrollbar is gone.
- Pull requests are filtered out of the issue list; only real issues are shown.

### Known limitations

- Token entry is still a temporary placeholder; there is no dedicated settings/configuration UI yet.
- GitHub is the only supported provider.
- The list shows the 50 most recent open issues; no search or filtering.

### Compatibility

- Verified against IntelliJ Platform 2025.2 through 2026.2

## [0.0.2] - 2026-07-21

### Added

- **IssueHub** tool window that lists issues for the current repository, with a **Refresh** action and double-click to open an issue in the browser.
- Automatic GitHub repository detection from the project's `.git/config`.
- **Add Token…** action that stores a GitHub personal access token in the IDE's secure credential store (`PasswordSafe`), read-only scope is enough.
- Issue rows showing basic info
- Pluggable issue-provider extension point (`com.github.vhrabar.issuehub.issueProvider`) with a GitHub implementation.

### Known limitations

- Token entry is a temporary placeholder; there is no dedicated settings/configuration UI yet.
- GitHub is the only supported provider.
- The list shows the 50 most recent open issues; no search or filtering.

### Compatibility

- Verified against IntelliJ Platform 2025.2 through 2026.2

[Unreleased]: https://github.com/vhrabar/IssueHub/compare/0.4.0...HEAD
[0.4.0]: https://github.com/vhrabar/IssueHub/compare/0.3.0...0.4.0
[0.3.0]: https://github.com/vhrabar/IssueHub/compare/0.2.1...0.3.0
[0.2.1]: https://github.com/vhrabar/IssueHub/compare/0.2.0...0.2.1
[0.2.0]: https://github.com/vhrabar/IssueHub/compare/0.1.1...0.2.0
[0.1.1]: https://github.com/vhrabar/IssueHub/compare/0.1.0...0.1.1
[0.1.0]: https://github.com/vhrabar/IssueHub/compare/0.0.4...0.1.0
[0.0.4]: https://github.com/vhrabar/IssueHub/compare/0.0.3...0.0.4
[0.0.3]: https://github.com/vhrabar/IssueHub/compare/v0.0.2...0.0.3
[0.0.2]: https://github.com/vhrabar/IssueHub/commits/v0.0.2
