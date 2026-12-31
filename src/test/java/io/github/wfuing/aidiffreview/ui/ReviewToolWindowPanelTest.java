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
                        VirtualFile src = root.findChild("src");
                        if (src == null) {
                            src = root.createChildDirectory(this, "src");
                        }
                        VirtualFile demo = src.findChild("demo");
                        if (demo == null) {
                            demo = src.createChildDirectory(this, "demo");
                        }
                        VirtualFile child = demo.findChild("ReviewWorkbenchDemo.java");
                        if (child == null) {
                            child = demo.createChildData(this, "ReviewWorkbenchDemo.java");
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

            // Default/realistic narrow sidebar: only the base file name is shown on the card.
            List<String> compactLabels = labelTexts(panel);
            assertTrue("narrow card must show the base file name: " + compactLabels,
                    compactLabels.stream().anyMatch(t -> t.equals("ReviewWorkbenchDemo.java")));
            assertFalse("narrow card must not show the directory-qualified relative path: " + compactLabels,
                    compactLabels.stream().anyMatch(t -> t.equals("src/demo/ReviewWorkbenchDemo.java")));
            assertFalse("narrow card must hide the status badge: " + compactLabels,
                    compactLabels.stream().anyMatch(t -> t.equals("MODIFIED") || t.equals("已修改")));
            List<String> compactButtons = buttonTexts(panel);
            assertFalse("narrow card must hide file actions: " + compactButtons,
                    compactButtons.contains("Save File") || compactButtons.contains("确认此文件"));
            assertFalse("narrow card must hide file cancel actions: " + compactButtons,
                    compactButtons.contains("Cancel File") || compactButtons.contains("取消此文件"));

            // Dragging the tool window wider reveals the full card again.
            panel.setSize(800, 600);
            panel.applyResponsiveLayout(800);
            List<String> wideLabels = labelTexts(panel);
            assertTrue("wide card must show the full relative path including the file name: " + wideLabels,
                    wideLabels.stream().anyMatch(t -> t.equals("src/demo/ReviewWorkbenchDemo.java")));
            assertTrue("wide card must show the file status: " + wideLabels,
                    wideLabels.stream().anyMatch(t -> t.equals("MODIFIED") || t.equals("已修改")));
            assertTrue("wide card must show hunk counts and +N -M statistics: " + wideLabels,
                    wideLabels.stream().anyMatch(t -> t.contains("1 hunk(s)") || t.contains("1 处</span>")));

            List<String> pendingButtons = buttonTexts(panel);
            assertFalse("hunk detail buttons should stay in the main editor only: " + pendingButtons,
                    pendingButtons.contains("Confirm & Save") || pendingButtons.contains("确认保存"));
            assertFalse("hunk detail buttons should stay in the main editor only: " + pendingButtons,
                    pendingButtons.contains("Cancel") || pendingButtons.contains("取消"));
            assertTrue("file-level Save File button missing: " + pendingButtons,
                    pendingButtons.contains("Save File") || pendingButtons.contains("确认此文件"));
            assertTrue("file-level Cancel File button missing: " + pendingButtons,
                    pendingButtons.contains("Cancel File") || pendingButtons.contains("取消此文件"));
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
