package io.github.wfuing.aidiffreview.action;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;

public final class CaptureCheckpointAction extends AbstractReviewAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = ActionUtils.getProject(e);
        if (project == null) {
            return;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service != null) {
            service.captureCheckpoint();
        }
    }

    @Override
    protected boolean isEnabled(@NotNull Project project, @NotNull AnActionEvent e) {
        return true;
    }
}
