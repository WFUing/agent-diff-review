package io.github.wfuing.aidiffreview.ui;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import org.jetbrains.annotations.NotNull;

/**
 * Opens IntelliJ's built-in side-by-side diff viewer between baseline and current content.
 */
public final class DiffViewerUtil {
    private DiffViewerUtil() {
    }

    public static void openSideBySideDiff(@NotNull Project project, @NotNull FileReviewState state) {
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(state.getFilePath());
        FileType fileType = file != null && file.isValid() ? file.getFileType() : PlainTextFileType.INSTANCE;

        DiffContentFactory factory = DiffContentFactory.getInstance();
        DocumentContent left = factory.create(project, state.getBaselineContent(), fileType);
        DocumentContent right = factory.create(project, state.getCurrentContent(), fileType);

        SimpleDiffRequest request = new SimpleDiffRequest(
                "Agent Diff Review: " + state.getRelativePath(),
                left,
                right,
                "Baseline (before agent)",
                "Current (after agent)"
        );
        DiffManager.getInstance().showDiff(project, request);
    }
}
