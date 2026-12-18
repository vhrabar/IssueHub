package com.github.vhrabar.issuehub.git

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.editor.selectedLines
import com.github.vhrabar.issuehub.editor.selectionIssueBody
import com.github.vhrabar.issuehub.toolWindow.fileNewIssue
import com.github.vhrabar.issuehub.toolWindow.writableIssueWriter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vfs.VfsUtilCore
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager

/**
 * Files an issue about the selected lines, or the caret's line, starting its description with a
 * link to them at the current commit and the code itself.
 *
 * The link is built from the file's own repository and remotes, not from the repository the project
 * reads issues from: code in a fork isn't in the upstream repository.
 */
class CreateIssueFromSelectionAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible =
            project != null &&
            file != null &&
            e.getData(CommonDataKeys.EDITOR) != null &&
            writableIssueWriter(project) != null &&
            GitRepositoryManager.getInstance(project).getRepositoryForFileQuick(file) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val writer = writableIssueWriter(project) ?: return
        val repository = GitRepositoryManager.getInstance(project).getRepositoryForFile(file) ?: return
        val path = VfsUtilCore.getRelativePath(file, repository.root) ?: return

        val document = editor.document
        val selection = editor.selectionModel
        val start = document.getLineNumber(selection.selectionStart)
        val end = document.getLineNumber(selection.selectionEnd)
        val lines = selectedLines(start, end, selection.selectionEnd - document.getLineStartOffset(end))
        val code =
            document.charsSequence
                .subSequence(document.getLineStartOffset(lines.first - 1), document.getLineEndOffset(lines.last - 1))
                .toString()

        val commit = repository.currentRevision
        // The remote called origin is the likeliest home of the code, so it is tried first.
        val remoteUrls = repository.remotes.sortedBy { it.name != ORIGIN }.flatMap { it.urls }
        val link = commit?.let { writer.permalink(project, remoteUrls, it, path, lines) }

        val notes =
            buildList {
                if (link == null) add(IssueHubBundle["create.note.noLink"])
                val changed = ChangeListManager.getInstance(project).getStatus(file) != FileStatus.NOT_CHANGED
                if (changed || FileDocumentManager.getInstance().isFileModified(file)) add(IssueHubBundle["create.note.uncommitted"])
                if (link != null && !isOnRemote(project, repository, commit)) {
                    add(IssueHubBundle["create.note.unpushed"])
                }
            }
        val location = if (lines.first == lines.last) "$path:${lines.first}" else "$path:${lines.first}-${lines.last}"
        fileNewIssue(project, selectionIssueBody(link, location, code, file.extension), notes)
    }

    /**
     * Whether some remote-tracking branch holds [commit], as of the last fetch. Asks git, under a
     * short progress dialog; when git can't answer, the commit is taken to be there, so no warning
     * is shown that may be wrong.
     */
    private fun isOnRemote(
        project: Project,
        repository: GitRepository,
        commit: String,
    ): Boolean =
        ProgressManager.getInstance().runProcessWithProgressSynchronously<Boolean, RuntimeException>(
            {
                val handler =
                    GitLineHandler(project, repository.root, GitCommand.BRANCH).apply {
                        addParameters("--remotes", "--contains", commit)
                    }
                val result = Git.getInstance().runCommand(handler)
                !result.success() || result.output.any { it.isNotBlank() }
            },
            IssueHubBundle["create.checkingRemote"],
            true,
            project,
        )

    private companion object {
        const val ORIGIN = "origin"
    }
}
