package io.github.wfuing.aidiffreview.settings;

import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.FormBuilder;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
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
    private JBCheckBox pluginEnabledCheckBox;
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
        pluginEnabledCheckBox = new JBCheckBox("Enable Agent Diff Review (master switch)");
        pluginEnabledCheckBox.setToolTipText(
                "When off, file watching, review state, editor decorations, notifications and the status bar are suspended"
        );

        mainPanel = FormBuilder.createFormBuilder()
                .addComponent(pluginEnabledCheckBox, 1)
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
        if (settings == null || inlineOverlayCheckBox == null || pluginEnabledCheckBox == null) {
            return false;
        }
        return settings.isPluginEnabled() != pluginEnabledCheckBox.isSelected()
                || settings.isInlineOverlayEnabled() != inlineOverlayCheckBox.isSelected()
                || settings.isWatchExternalChanges() != watchExternalCheckBox.isSelected()
                || settings.isUseGitBaselineFallback() != gitBaselineCheckBox.isSelected();
    }

    @Override
    public void apply() {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null || inlineOverlayCheckBox == null || pluginEnabledCheckBox == null) {
            return;
        }
        boolean wasEnabled = settings.isPluginEnabled();
        boolean enabled = pluginEnabledCheckBox.isSelected();
        settings.setPluginEnabled(enabled);
        settings.setInlineOverlayEnabled(inlineOverlayCheckBox.isSelected());
        settings.setWatchExternalChanges(watchExternalCheckBox.isSelected());
        settings.setUseGitBaselineFallback(gitBaselineCheckBox.isSelected());
        if (wasEnabled != enabled) {
            ReviewSessionService service = ReviewSessionService.getInstance(project);
            if (service != null) {
                service.onPluginEnabledChanged(enabled);
            }
        }
    }

    @Override
    public void reset() {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null || inlineOverlayCheckBox == null || pluginEnabledCheckBox == null) {
            return;
        }
        pluginEnabledCheckBox.setSelected(settings.isPluginEnabled());
        inlineOverlayCheckBox.setSelected(settings.isInlineOverlayEnabled());
        watchExternalCheckBox.setSelected(settings.isWatchExternalChanges());
        gitBaselineCheckBox.setSelected(settings.isUseGitBaselineFallback());
    }
}
