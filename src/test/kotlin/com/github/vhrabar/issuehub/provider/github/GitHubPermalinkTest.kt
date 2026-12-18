package com.github.vhrabar.issuehub.provider.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubPermalinkTest {
    private val commit = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `a github dot com remote links to the lines at the commit`() {
        assertEquals(
            "https://github.com/octocat/hello-world/blob/$commit/src/Main.kt#L3-L7",
            GitHubIssueProvider.blobUrl(listOf("git@github.com:octocat/hello-world.git"), emptyList(), commit, "src/Main.kt", 3..7),
        )
    }

    @Test
    fun `a single line gets a single anchor`() {
        assertEquals(
            "https://github.com/octocat/hello-world/blob/$commit/README.md#L12",
            GitHubIssueProvider.blobUrl(listOf("https://github.com/octocat/hello-world"), emptyList(), commit, "README.md", 12..12),
        )
    }

    @Test
    fun `an enterprise remote links to its own server`() {
        assertEquals(
            "https://ghe.example.com/team/service/blob/$commit/app/Service.kt#L1-L2",
            GitHubIssueProvider.blobUrl(
                listOf("ssh://git@ghe.example.com:2222/team/service.git"),
                listOf("https://ghe.example.com/api/v3"),
                commit,
                "app/Service.kt",
                1..2,
            ),
        )
    }

    @Test
    fun `spaces and other characters in the path are encoded, the slashes kept`() {
        assertEquals(
            "https://github.com/octocat/hello-world/blob/$commit/my%20docs/a%23b%2Bc.md#L1",
            GitHubIssueProvider.blobUrl(listOf("git@github.com:octocat/hello-world.git"), emptyList(), commit, "my docs/a#b+c.md", 1..1),
        )
    }

    @Test
    fun `the first remote on github is used, skipping others`() {
        assertEquals(
            "https://github.com/fork/hello-world/blob/$commit/a.kt#L1",
            GitHubIssueProvider.blobUrl(
                listOf(
                    "https://gitlab.com/someone/else.git",
                    "git@github.com:fork/hello-world.git",
                    "git@github.com:octocat/hello-world.git",
                ),
                emptyList(),
                commit,
                "a.kt",
                1..1,
            ),
        )
    }

    @Test
    fun `no link when no remote is on github`() {
        assertNull(GitHubIssueProvider.blobUrl(listOf("https://gitlab.com/someone/else.git"), emptyList(), commit, "a.kt", 1..1))
        assertNull(GitHubIssueProvider.blobUrl(emptyList(), emptyList(), commit, "a.kt", 1..1))
        // An Enterprise host only counts once an account is on it.
        assertNull(GitHubIssueProvider.blobUrl(listOf("git@ghe.example.com:team/service.git"), emptyList(), commit, "a.kt", 1..1))
    }
}
