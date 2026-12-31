package io.github.wfuing.aidiffreview.settings;

import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;

/**
 * Settings UI under Tools -> Agent Diff Review.
 */
public final class AiDiffReviewConfigurable implements Configurable {
    private final Project project;

    private JPanel mainPanel;
    private JBCheckBox inlineOverlayCheckBox;
    private JBCheckBox watchExternalCheckBox;
    private JBCheckBox gitBaselineCheckBox;

    public AiDiffReviewConfigurable(Project project) {
        this.project = project;
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Title) String getDisplayName() {
        return "Agent Diff Review";
    }

    @Override
    public @Nullable JComponent createComponent() {
        inlineOverlayCheckBox = new JBCheckBox("Enable inline Agent diff overlay (highlight + Accept/Reject buttons)");
        watchExternalCheckBox = new JBCheckBox("Watch external file changes (Codex, Claude Code, etc.)");
        gitBaselineCheckBox = new JBCheckBox("Use Git HEAD as the first baseline for tracked files");

        mainPanel = FormBuilder.createFormBuilder()
                .addComponent(inlineOverlayCheckBox, 1)
                .addComponent(watchExternalCheckBox, 1)
                .addComponent(gitBaselineCheckBox, 1)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return mainPanel;
    }

    @Override
    public boolean isModified() {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null || inlineOverlayCheckBox == null) {
            return false;
        }
        return settings.isInlineOverlayEnabled() != inlineOverlayCheckBox.isSelected()
                || settings.isWatchExternalChanges() != watchExternalCheckBox.isSelected()
                || settings.isUseGitBaselineFallback() != gitBaselineCheckBox.isSelected();
    }

    @Override
    public void apply() {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null || inlineOverlayCheckBox == null) {
            return;
        }
        settings.setInlineOverlayEnabled(inlineOverlayCheckBox.isSelected());
        settings.setWatchExternalChanges(watchExternalCheckBox.isSelected());
        settings.setUseGitBaselineFallback(gitBaselineCheckBox.isSelected());
    }

    @Override
    public void reset() {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null || inlineOverlayCheckBox == null) {
            return;
        }
        inlineOverlayCheckBox.setSelected(settings.isInlineOverlayEnabled());
        watchExternalCheckBox.setSelected(settings.isWatchExternalChanges());
        gitBaselineCheckBox.setSelected(settings.isUseGitBaselineFallback());
    }
}
