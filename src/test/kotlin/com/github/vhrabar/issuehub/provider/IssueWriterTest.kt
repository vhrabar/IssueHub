package com.github.vhrabar.issuehub.provider

import com.github.vhrabar.issuehub.model.IssuePage
import com.github.vhrabar.issuehub.model.IssueQuery
import com.intellij.openapi.project.Project
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking

class IssueWriterTest : BasePlatformTestCase() {
    /** Only what [IssueProvider] requires, as a provider written before writes existed has it. */
    private class ReadOnlyProvider : IssueProvider {
        override val identifier = "read-only"
        override val displayName = "Read-only"

        override fun isApplicable(project: Project) = true

        override fun sourceLabel(project: Project) = "read/only"

        override suspend fun fetchIssues(
            project: Project,
            query: IssueQuery,
        ) = IssuePage(emptyList())
    }

    fun testAProviderWithoutAWriterIsReadOnlyAndStillServesIssues() {
        val provider: IssueProvider = ReadOnlyProvider()

        assertNull(provider as? IssueWriter)
        assertEquals(IssuePage(emptyList()), runBlocking { provider.fetchIssues(project, IssueQuery()) })
    }
}
