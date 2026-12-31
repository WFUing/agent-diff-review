package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;

import javax.swing.JButton;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies the review workbench builds both its empty state and hunk action cards on a real
 * IntelliJ project service without throwing during box-layout/rounded-button creation.
 */
public class ReviewToolWindowPanelTest extends BasePlatformTestCase {
    public void testEmptyStateAndPendingFileCardsExposeConfirmAndCancelActions() throws Exception {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        assertNotNull(service);
        ReviewToolWindowPanel panel = new ReviewToolWindowPanel(getProject());
        try {
            List<String> emptyButtons = buttonTexts(panel);
            assertTrue(emptyButtons.contains("Confirm & Save All") || emptyButtons.contains("确认保存全部"));

            VirtualFile root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
            assertNotNull(root);
            VirtualFile file = ApplicationManager.getApplication().runWriteAction(
                    (com.intellij.openapi.util.ThrowableComputable<VirtualFile, IOException>) () -> {
                        VirtualFile child = root.findChild("ReviewWorkbenchDemo.java");
                        if (child == null) {
                            child = root.createChildData(this, "ReviewWorkbenchDemo.java");
                        }
                        VfsUtil.saveText(child, "class ReviewWorkbenchDemo {\n    int value = 2;\n}\n");
                        return child;
                    }
            );
            String path = file.getPath();
            service.captureBaselineForContent(path, "class ReviewWorkbenchDemo {\n    int value = 1;\n}\n");
            service.markFileChanged(path);
            service.flushPendingChanges();
            assertNotNull(service.getStateForPath(path));

            List<String> pendingButtons = buttonTexts(panel);
            assertTrue("line-level Confirm button missing: " + pendingButtons,
                    pendingButtons.contains("Confirm") || pendingButtons.contains("确认"));
            assertTrue("line-level Revert button missing: " + pendingButtons,
                    pendingButtons.contains("Revert") || pendingButtons.contains("撤回"));

            panel.applyResponsiveLayout(360);
            List<String> compactLabels = labelTexts(panel);
            assertTrue("narrow tool window should show only the file name: " + compactLabels,
                    compactLabels.stream().anyMatch(t -> t.contains("ReviewWorkbenchDemo.java") && !t.contains(": L2")));
            assertFalse("narrow tool window must hide detailed line content",
                    compactLabels.stream().anyMatch(t -> t.contains("ReviewWorkbenchDemo.java") && t.contains("value")));

            panel.applyResponsiveLayout(800);
            List<String> wideLabels = labelTexts(panel);
            assertTrue("wide tool window should show file, line number and full change detail: " + wideLabels,
                    wideLabels.stream().anyMatch(t -> t.contains("ReviewWorkbenchDemo.java")
                            && t.contains(": L2") && t.contains("value")));

            JButton confirm = findButton(panel, "Confirm", "确认");
            assertNotNull(confirm);
            confirm.doClick();
            assertNull("confirming the only changed line should remove it from the list",
                    service.getStateForPath(path));
            List<String> afterConfirm = buttonTexts(panel);
            assertFalse(afterConfirm.contains("Confirm") || afterConfirm.contains("确认"));
            assertFalse(afterConfirm.contains("Revert") || afterConfirm.contains("撤回"));
        } finally {
            panel.dispose();
            service.acceptAll();
        }
    }

    private static List<String> buttonTexts(Container root) {
        List<String> texts = new ArrayList<>();
        collectButtons(root, texts);
        return texts;
    }

    private static JButton findButton(Container root, String... labels) {
        if (root instanceof JButton) {
            String text = ((JButton) root).getText();
            for (String label : labels) {
                if (label.equals(text)) {
                    return (JButton) root;
                }
            }
        }
        if (root instanceof Container) {
            for (Component child : ((Container) root).getComponents()) {
                if (child instanceof Container) {
                    JButton found = findButton((Container) child, labels);
                    if (found != null) {
                        return found;
                    }
                } else if (child instanceof JButton) {
                    for (String label : labels) {
                        if (label.equals(((JButton) child).getText())) {
                            return (JButton) child;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static List<String> labelTexts(Container root) {
        List<String> texts = new ArrayList<>();
        collectLabels(root, texts);
        return texts;
    }

    private static void collectLabels(Component component, List<String> texts) {
        if (component instanceof JLabel) {
            String text = ((JLabel) component).getText();
            if (text != null) {
                texts.add(text);
            }
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                collectLabels(child, texts);
            }
        }
    }

    private static void collectButtons(Component component, List<String> texts) {
        if (component instanceof JButton) {
            texts.add(((JButton) component).getText());
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                collectButtons(child, texts);
            }
        }
    }
}
