package io.github.wfuing.aidiffreview.action;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import io.github.wfuing.aidiffreview.editor.EditorDiffDecorationManager;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;
import org.jetbrains.annotations.NotNull;

public final class ToggleReviewModeAction extends AbstractReviewAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = ActionUtils.getProject(e);
        if (project == null) {
            return;
        }
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null) {
            return;
        }
        boolean enabled = !settings.isInlineOverlayEnabled();
        settings.setInlineOverlayEnabled(enabled);
        EditorDiffDecorationManager manager = EditorDiffDecorationManager.getInstance(project);
        if (manager != null) {
            manager.refreshAll();
        }
        String message = enabled
                ? "Inline AI diff overlay enabled."
                : "Inline AI diff overlay hidden. Pending changes are still available in the AI Diff Review tool window.";
        try {
            NotificationGroupManager.getInstance()
                    .getNotificationGroup("AI Diff Review")
                    .createNotification("AI Diff Review", message, NotificationType.INFORMATION)
                    .notify(project);
        } catch (Throwable ignored) {
            // Notification is optional.
        }
    }

    @Override
    protected boolean isEnabled(@NotNull Project project, @NotNull AnActionEvent e) {
        return true;
    }
}
