package io.github.wfuing.aidiffreview.action;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;

public final class RejectFileAction extends AbstractReviewAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = ActionUtils.getProject(e);
        VirtualFile file = ActionUtils.getFile(e);
        if (project == null || file == null) {
            return;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service != null) {
            service.rejectFile(file.getPath());
        }
    }

    @Override
    protected boolean isEnabled(@NotNull Project project, @NotNull AnActionEvent e) {
        VirtualFile file = ActionUtils.getFile(e);
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        return file != null && service != null && service.getStateForFile(file) != null;
    }
}
