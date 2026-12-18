package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.provider.WriteOutcomeUnknownException
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class FailureTextTest : BasePlatformTestCase() {
    fun testAnUnconfirmedWriteNamesTheServerAndAsksToCheckFirst() {
        assertEquals(
            "github.com didn't confirm the change. Check whether it went through before trying again.",
            describeFailure(WriteOutcomeUnknownException("github.com", "timed out"), "GitHub"),
        )
    }

    fun testAnUnconfirmedWriteFallsBackToTheProviderName() {
        val text = describeFailure(WriteOutcomeUnknownException(null, "timed out"), "GitHub")

        assertTrue(text, text.startsWith("GitHub didn't confirm"))
    }
}
