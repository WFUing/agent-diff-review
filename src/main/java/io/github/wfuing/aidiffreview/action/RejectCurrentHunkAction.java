package io.github.wfuing.aidiffreview.action;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;

public final class RejectCurrentHunkAction extends AbstractReviewAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = ActionUtils.getProject(e);
        Editor editor = ActionUtils.getEditor(e);
        VirtualFile file = ActionUtils.getFile(e);
        if (project == null || editor == null || file == null) {
            return;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service == null) {
            return;
        }
        int line = editor.getCaretModel().getLogicalPosition().line;
        DiffHunk hunk = service.findHunkAtLine(file.getPath(), line);
        if (hunk != null) {
            service.rejectHunk(file.getPath(), hunk.getIndex());
        }
    }

    @Override
    protected boolean isEnabled(@NotNull Project project, @NotNull AnActionEvent e) {
        VirtualFile file = ActionUtils.getFile(e);
        if (file == null) {
            return false;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service == null) {
            return false;
        }
        Editor editor = ActionUtils.getEditor(e);
        if (editor == null) {
            return false;
        }
        int line = editor.getCaretModel().getLogicalPosition().line;
        return service.findHunkAtLine(file.getPath(), line) != null;
    }
}
