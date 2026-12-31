package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.StatusBarWidget;
import com.intellij.openapi.wm.StatusBarWidgetFactory;
import org.jetbrains.annotations.NotNull;

/**
 * Registers the Agent Diff Review status bar widget.
 */
public final class ReviewStatusBarWidgetFactory implements StatusBarWidgetFactory {
    public static final String ID = "AiDiffReviewStatusBar";

    @Override
    public @NotNull String getId() {
        return ID;
    }

    @Override
    public @NotNull String getDisplayName() {
        return "Agent Diff Review";
    }

    @Override
    public boolean isAvailable(@NotNull Project project) {
        return true;
    }

    @Override
    public @NotNull StatusBarWidget createWidget(@NotNull Project project) {
        return new ReviewStatusBarWidget(project);
    }

    @Override
    public boolean isEnabledByDefault() {
        return true;
    }
}
