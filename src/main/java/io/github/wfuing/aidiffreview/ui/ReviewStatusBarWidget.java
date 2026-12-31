package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.openapi.wm.StatusBarWidget;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.util.Consumer;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * Status bar summary: "Agent Diff: N files (+X -Y)". Clicking opens the review tool window.
 */
public final class ReviewStatusBarWidget implements StatusBarWidget, StatusBarWidget.TextPresentation {
    private final Project project;
    private final Runnable serviceListener;
    private volatile StatusBar statusBar;

    public ReviewStatusBarWidget(@NotNull Project project) {
        this.project = project;
        this.serviceListener = () -> {
            StatusBar bar = this.statusBar;
            if (bar != null && !this.project.isDisposed()) {
                bar.updateWidget(ID());
            }
        };
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service != null) {
            service.addListener(serviceListener);
        }
    }

    @Override
    public @NotNull String ID() {
        return ReviewStatusBarWidgetFactory.ID;
    }

    @Override
    public @NotNull WidgetPresentation getPresentation() {
        return this;
    }

    @Override
    public void install(@NotNull StatusBar statusBar) {
        this.statusBar = statusBar;
    }

    @Override
    public @NotNull String getText() {
        if (project.isDisposed()) {
            return "";
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service == null) {
            return "";
        }
        List<FileReviewState> states = service.getReviewStates();
        if (states.isEmpty()) {
            return "";
        }
        int added = 0;
        int deleted = 0;
        for (FileReviewState state : states) {
            added += state.getTotalAddedLines();
            deleted += state.getTotalDeletedLines();
        }
        return "Agent Diff: " + states.size() + " files (+" + added + " -" + deleted + ")";
    }

    @Override
    public float getAlignment() {
        return Component.CENTER_ALIGNMENT;
    }

    @Override
    public @Nullable String getTooltipText() {
        return "Pending agent code changes. Click to open Agent Diff Review.";
    }

    @Override
    public @Nullable Consumer<MouseEvent> getClickConsumer() {
        return event -> ApplicationManager.getApplication().invokeLater(this::showToolWindow);
    }

    private void showToolWindow() {
        if (project.isDisposed()) {
            return;
        }
        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow("Agent Diff Review");
        if (toolWindow != null) {
            toolWindow.show();
        }
    }

    @Override
    public void dispose() {
        this.statusBar = null;
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service != null) {
            service.removeListener(serviceListener);
        }
    }
}
