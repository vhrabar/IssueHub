package com.github.vhrabar.issuehub.editor

/*
 * Turning a selection in the editor into the start of an issue: which lines it covers, and the
 * description that quotes them.
 */

/**
 * The lines a selection covers, counted from 1 as GitHub's `#L` anchors are.
 *
 * [startLine] and [endLine] are the editor's, counted from 0. A selection that ends at the very
 * start of a line, as selecting whole lines does, doesn't include that line.
 */
internal fun selectedLines(
    startLine: Int,
    endLine: Int,
    endColumn: Int,
): IntRange {
    val last = if (endLine > startLine && endColumn == 0) endLine - 1 else endLine
    return (startLine + 1)..(last + 1)
}

/** A fence one backtick longer than any run of backticks in [code], and never shorter than three. */
internal fun codeFence(code: String): String {
    val longest = Regex("`+").findAll(code).maxOfOrNull { it.value.length } ?: 0
    return "`".repeat(maxOf(3, longest + 1))
}

/**
 * The description an issue about [code] starts with: the link to the lines when there is one,
 * otherwise [location] in words, then the code itself, fenced and tagged with [language].
 */
internal fun selectionIssueBody(
    link: String?,
    location: String,
    code: String,
    language: String?,
): String {
    val fence = codeFence(code)
    val snippet = code.trimEnd('\n', '\r')
    return "${link ?: location}\n\n$fence${language.orEmpty()}\n$snippet\n$fence\n"
}
