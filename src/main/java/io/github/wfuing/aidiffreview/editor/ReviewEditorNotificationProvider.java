package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotificationProvider;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import io.github.wfuing.aidiffreview.ui.DiffViewerUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.util.Locale;
import java.util.function.Function;

/**
 * File-level review banner shown directly above the main editor. It gives every pending file an
 * obvious one-click "Confirm & Save File" or "Cancel File Changes" action, in addition to the
 * per-hunk buttons rendered inside the editor.
 */
public final class ReviewEditorNotificationProvider implements EditorNotificationProvider {
    @Override
    public @NotNull Function<? super FileEditor, ? extends JComponent> collectNotificationData(
            @NotNull Project project,
            @NotNull VirtualFile file
    ) {
        if (file.isDirectory()) {
            return editor -> null;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        FileReviewState state = service == null ? null : service.getStateForFile(file);
        if (state == null || state.getHunks().isEmpty()) {
            return editor -> null;
        }
        return editor -> createPanel(project, file, state, service);
    }

    private @NotNull JComponent createPanel(
            Project project,
            VirtualFile file,
            FileReviewState state,
            ReviewSessionService service
    ) {
        boolean chinese = isChinese();
        String path = file.getPath();
        EditorNotificationPanel panel = new EditorNotificationPanel(EditorNotificationPanel.Status.Info);
        String summary = chinese
                ? "Agent Diff Review：此文件有 " + state.getHunks().size() + " 处待确认改动（+" + state.getTotalAddedLines() + " -" + state.getTotalDeletedLines() + "）"
                : "Agent Diff Review: " + state.getHunks().size() + " pending change(s) (+" + state.getTotalAddedLines() + " -" + state.getTotalDeletedLines() + ")";
        panel.text(summary);
        panel.createActionLabel(chinese ? "确认保存此文件" : "Confirm & Save File", () -> service.acceptFile(path));
        panel.createActionLabel(chinese ? "取消此文件更改" : "Cancel File Changes", () -> service.rejectFile(path));
        panel.createActionLabel(chinese ? "查看差异" : "View Diff", () -> DiffViewerUtil.openSideBySideDiff(project, state));
        return panel;
    }

    private static boolean isChinese() {
        return "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }
}
