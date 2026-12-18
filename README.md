<!-- Light mode -->
![Logo (light)](assets/issuehub-banner-light.svg#gh-light-mode-only)

<!-- Dark mode -->
![Logo (dark)](assets/issuehub-banner-dark.svg#gh-dark-mode-only)
# IssueHub

![GitHub Actions Workflow Status](https://img.shields.io/github/actions/workflow/status/vhrabar/IssueHub/build.yml?style=for-the-badge)
[![Version](https://img.shields.io/jetbrains/plugin/v/33044.svg?style=for-the-badge)](https://plugins.jetbrains.com/plugin/33044)
[![Downloads](https://img.shields.io/jetbrains/plugin/d/33044.svg?style=for-the-badge)](https://plugins.jetbrains.com/plugin/33044)


<!-- Plugin description -->
**IssueHub** brings your GitHub issues into the IDE. Browse, discuss and file issues for the current
repository from a dedicated tool window, without leaving your editor.

- Lists issues for the GitHub repository detected from your project's Git remote
- Shows issue number, title, labels, and assignee
- Search issue titles and bodies, and filter by state, author, assignee, labels or milestone
- Sort by creation date, last update or comment count
- Opens an issue as an editor tab, full width and splittable next to your code, with the description
  rendered in the IDE's own styling
- Reads the whole thread in that tab: comments alongside closes, reopens, label, assignee and
  milestone changes, title edits, and references from other issues and commits
- Keeps the issue's assignees, labels, projects (with the fields each board tracks, such as status,
  size, estimate and dates), milestone, and the pull requests and branches opened for it in a
  sidebar beside the thread, the way GitHub's own issue page does
- Comments on an issue from its tab, with a preview rendered by GitHub, and closes or reopens it,
  optionally with a closing comment
- Renames an issue, and edits its assignees, labels and milestone from the sidebar
- Files new issues, including one about the code you've selected, which links to those lines and
  quotes them
- Jumps to the issue on GitHub whenever you need the browser
- Keeps accounts under **Settings | Tools | IssueHub**: paste a token and have it checked against the
  server before it is saved, or adopt a GitHub account your IDE is already signed in with, on
  github.com or on an Enterprise host
- Stores every token in the IDE's secure credential store, never in plain text

<!-- Plugin description end -->

## Screenshots

**Issue list** with search, filters and sorting:

<img src="https://raw.githubusercontent.com/vhrabar/IssueHub/main/assets/screenshot-list.png" alt="IssueHub issue list with filters" width="480">

**Issue tab** with the rendered thread and GitHub's sidebar sections:

<img src="https://raw.githubusercontent.com/vhrabar/IssueHub/main/assets/screenshot-issue.png" alt="An issue opened in an editor tab, with its sidebar" width="800">

**Accounts** under Settings | Tools | IssueHub:

<img src="https://raw.githubusercontent.com/vhrabar/IssueHub/main/assets/screenshot-settings.png" alt="IssueHub accounts settings page" width="560">

## Usage (Alpha)

1. Open a project whose Git remote points at a GitHub repository, IssueHub reads the repo from
   `.git/config` automatically.
2. Open the **IssueHub** tool window.
3. Click **Settings…** to open **Settings | Tools | IssueHub**, then add an account: paste a personal
   access token, or pick one of the GitHub accounts the IDE is already signed in with under
   *Settings | Version Control | GitHub*. The token is checked before it is saved, and the page then
   shows whose account it is and which scopes it carries. Public repositories are readable without an
   account, at a much lower rate limit.
4. Click **Refresh** to load issues. Double-click an issue to open it as an editor tab, titled with
   the issue number; **Open on GitHub** there opens the same issue in your browser.
5. The issue tab shows the description and, below it, the issue's history as a thread of cards:
   comments plus the closes, reopens, label, assignee and milestone changes and title edits around
   them. **Refresh** in that tab re-reads the issue from GitHub.
6. The sidebar down the right of that tab carries **Assignees**, **Labels**, **Projects**,
   **Milestone** and **Development**, the way GitHub's own issue page does. **Projects** lists each
   board the issue is on together with that board's own fields for it, whatever they are called:
   status, size, estimate, start and target dates, iteration. **Development** lists the pull requests
   that will close the issue, marked open, draft, merged or closed, and the branches opened for it.
   Drag the divider to resize the sidebar; the IDE remembers where you left it.
7. Use the search field and the **State / Author / Assignee / Label / Milestone / Sort** dropdowns to
   narrow the list; **Reset** clears everything back to open issues, newest first. **Assignee** offers
   **Assigned to me** once your account's login is known, and **Sort** includes the issue number.

### Changing issues

These need an account whose token may write issues; see [Required token scope](#required-token-scope).
With a read-only account, none of these controls appear.

1. **Comment** from the box under an issue's thread, or press <kbd>Ctrl</kbd>+<kbd>Enter</kbd>
   (<kbd>⌘</kbd>+<kbd>Enter</kbd> on macOS). **Preview** shows the comment as GitHub will render it,
   `#123` references and @-mentions included. What you type is kept as a draft for each issue until
   GitHub has the comment, even if the tab is closed, but not across a restart of the IDE.
2. **Close as completed** sits next to **Comment**; its menu adds **Close as not planned**, and
   **Close with comment**, which posts what's in the box first. A closed issue offers **Reopen**.
3. **Edit** next to the title renames the issue: <kbd>Enter</kbd> saves, <kbd>Esc</kbd> cancels.
4. **Edit** beside **Assignees**, **Labels** or **Milestone** in the sidebar opens a list of what
   the repository offers. The change is sent when the list closes. GitHub silently skips labels,
   assignees and milestones from anyone below triage access, and the sidebar says when it did.
5. **New Issue…** in the tool window opens a form for the title, a description with the same
   preview, and the labels, assignees and milestone to start with. The issue opens in a tab once
   GitHub has filed it.
6. **Create Issue from Selection…** in the editor's right-click menu starts that form with a link to
   the selected lines at the current commit, followed by the code itself. The link is built from the
   file's own Git remote, so code in a fork links to the fork. The form warns when the file has
   uncommitted changes, or when the commit isn't pushed yet, as the link wouldn't open until it is.
   This needs the IDE's Git plugin, which is enabled by default.

Whatever you change shows up in the list and in any open tab straight away, without reloading. A
change is sent once and never retried on its own: if the connection drops before GitHub answers,
IssueHub says it can't tell whether the change went through, so refresh before trying again.

The list stays on screen while it reloads, and when GitHub can't be reached the last result stays
with a **Retry** link above it. **Settings | Tools | IssueHub** can also refresh it automatically, for
every project; that only runs while the tool window is visible and only the first page is loaded.

Filtering and sorting run on GitHub's side, so the results are the whole repository's issues, not
just the ones already on screen. Typing in the search field uses GitHub's search endpoint, which is
rate limited more tightly than the plain issue list, an authenticated token raises that limit
considerably.

### Required token scope

| Repository | Token type | Scope / permission needed                                                                                                                                |
|------------|------------|----------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Public** | none, or any token | Reads without authentication (60 req/hr); any token, even one with **no scopes**, just raises the rate limit.                                            |
| **Private** | fine-grained PAT | Repository access + **Issues: Read-only** (Metadata: Read is included automatically).                                                                    |
| **Private** | classic PAT | `repo`: note this is the *only* classic scope that reads private repos, and it grants full read/write. Prefer a fine-grained token for read-only access. |
| **Any**, to change issues | fine-grained PAT | Repository access + **Issues: Read and write**. |
| **Any**, to change issues | classic PAT | `repo`, or `public_repo` if you only need public repositories. |
| **Any**, for the sidebar's **Projects** and **Development** | fine-grained or classic | Both read GitHub's GraphQL API, which needs a token even on a public repo. Boards additionally need **Projects: Read-only** (fine-grained) or `read:project` (classic). |

Browsing never needs write access, so a read-only token keeps working. To stay read-only on private
repos, use a fine-grained token with **Issues: Read-only**, as classic tokens can't scope down to that.

A token never allows more than your own role in the repository does: labels, assignees and milestones
also need triage access or higher. Fine-grained tokens can only write to repositories that belong to you or
to an organization you're a member of, so changing issues in someone else's public repository takes a classic token.

The accounts page shows whether each account is **Read-only** or **Read & write**. GitHub publishes no
scopes for fine-grained tokens, so those show **Write access is checked on first write** instead. If
GitHub then refuses a change because of the token, IssueHub says which permission is missing and treats
that repository as read-only until you restart the IDE or add the account again. When you add an account,
the page also lists the scopes its token carries and warns if `read:project` is missing.

## Installation

[![Install from JetBrains Marketplace](https://img.shields.io/badge/JetBrains%20Marketplace-Install-blue?logo=jetbrains&style=for-the-badge)](https://plugins.jetbrains.com/plugin/33044)

- Using the IDE built-in plugin system:

  <kbd>Settings/Preferences</kbd> > <kbd>Plugins</kbd> > <kbd>Marketplace</kbd> > <kbd>Search for "IssueHub"</kbd> >
  <kbd>Install</kbd>

- Using JetBrains Marketplace:

  Go to [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/33044) and install it by clicking the <kbd>Install to ...</kbd> button in case your IDE is running.

  You can also download the [latest release](https://plugins.jetbrains.com/plugin/33044/versions) from JetBrains Marketplace and install it manually using
  <kbd>Settings/Preferences</kbd> > <kbd>Plugins</kbd> > <kbd>⚙️</kbd> > <kbd>Install plugin from disk...</kbd>

- Manually:

  Download the [latest release](https://github.com/vhrabar/IssueHub/releases/latest) and install it manually using
  <kbd>Settings/Preferences</kbd> > <kbd>Plugins</kbd> > <kbd>⚙️</kbd> > <kbd>Install plugin from disk...</kbd>

## Contributing

Bug reports and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) covers building the plugin,
how the code is laid out, and how to add support for another issue tracker.

## License
This project is licensed under the Apache License v2 - see the [LICENSE](LICENSE) file for details

Copyright © 2026 Vedran Hrabar

---
Plugin based on the [IntelliJ Platform Plugin Template][template].

[template]: https://github.com/JetBrains/intellij-platform-plugin-template
[docs:plugin-description]: https://plugins.jetbrains.com/docs/intellij/plugin-user-experience.html#plugin-description-and-presentation
