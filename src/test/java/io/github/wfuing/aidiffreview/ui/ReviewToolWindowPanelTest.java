package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.ColoredTreeCellRenderer;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JTree;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Exercises the real IntelliJ tool-window component: a native variable-height file tree, its
 * narrow/wide rendering, flat-list toggle and selected-file Confirm/Cancel actions.
 */
public class ReviewToolWindowPanelTest extends BasePlatformTestCase {
    public void testNativeFileTreeAdaptiveRowsFlatModeAndSelectedFileActions() throws Exception {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        assertNotNull(service);
        ReviewToolWindowPanel panel = new ReviewToolWindowPanel(getProject());
        try {
            JButton saveAll = findButton(panel, "Save All", "确认保存全部");
            JButton cancelAll = findButton(panel, "Cancel All", "取消全部");
            JButton saveFile = findButton(panel, "Save File", "确认此文件");
            JButton cancelFile = findButton(panel, "Cancel File", "取消此文件");
            JButton collapse = findButton(panel, "Collapse", "折叠");
            JButton expand = findButton(panel, "Expand", "展开");
            assertNotNull(saveAll);
            assertNotNull(cancelAll);
            assertNotNull(saveFile);
            assertNotNull(cancelFile);
            assertNotNull(collapse);
            assertNotNull(expand);
            assertFalse("empty queue has no selected-file save", saveFile.isEnabled());
            assertFalse("empty queue has no selected-file cancel", cancelFile.isEnabled());
            assertFalse("empty queue has nothing to collapse", collapse.isEnabled());
            assertFalse("empty queue has nothing to expand", expand.isEnabled());
            assertFalse(panel.getFileTree().isRootVisible());

            String dir = "src-" + UUID.randomUUID().toString().substring(0, 8);
            String relative = dir + "/demo/ReviewWorkbenchDemo.java";
            String firstPath = createFile(relative, "class ReviewWorkbenchDemo {\n    int value = 2;\n}\n").getPath();
            String otherRelative = dir + "/demo/OtherDemo.java";
            VirtualFile second = createFile(otherRelative, "class OtherDemo {\n    int other = 2;\n}\n");
            String secondPath = second.getPath();
            String firstBaseline = "class ReviewWorkbenchDemo {\n    int value = 1;\n}\n";
            String secondBaseline = "class OtherDemo {\n    int other = 1;\n}\n";
            // Establish both baselines before flushing any VFS event; otherwise a just-created
            // second file can be queued as a brand-new file with an empty baseline.
            service.captureBaselineForContent(firstPath, firstBaseline);
            service.captureBaselineForContent(secondPath, secondBaseline);
            service.markFileChanged(firstPath);
            service.markFileChanged(secondPath);
            service.flushPendingChanges();
            assertNotNull(service.getStateForPath(firstPath));
            assertNotNull(service.getStateForPath(secondPath));

            JTree tree = panel.getFileTree();
            assertEquals("row height must follow font/renderer instead of a fixed card height", 0, tree.getRowHeight());
            assertTrue(tree.getCellRenderer() instanceof ColoredTreeCellRenderer);
            assertTrue("pending queue must not contain line/hunk rows",
                    panel.displayedRowTexts().stream().noneMatch(text -> text.contains(":L")));

            // Narrow directory tree: a single-child directory chain is one compact row, and each
            // file row shows only its base name.
            String compactDirectory = dir + "/demo/";
            List<String> rows = panel.displayedRowTexts();
            assertTrue("single-child directory chain must collapse into one row: " + rows,
                    rows.contains(compactDirectory));
            assertFalse("parent directory must not occupy its own row: " + rows, rows.contains(dir + "/"));
            assertFalse("child directory must not occupy its own row: " + rows, rows.contains("demo/"));
            assertTrue("first file must be listed by base name: " + rows, rows.contains("ReviewWorkbenchDemo.java"));
            assertTrue("second file must be listed by base name: " + rows, rows.contains("OtherDemo.java"));
            assertFalse("narrow tree row must not repeat the directory-qualified path: " + rows,
                    rows.stream().anyMatch(text -> text.contains(dir + "/demo/ReviewWorkbenchDemo.java")));
            assertFalse("narrow rows must not show status/statistics: " + rows,
                    rows.stream().anyMatch(text -> text.contains("MODIFIED") || text.contains("已修改")
                            || text.contains("+1") || text.contains("1 hunk") || text.contains("1 处")));

            // Wide tree: same one-line rows, now with status, +/- totals and hunk count.
            panel.applyResponsiveLayout(800);
            rows = panel.displayedRowTexts();
            assertTrue("wide file row must show name first, then light directory, status and stats: " + rows,
                    rows.stream().anyMatch(text -> text.startsWith("ReviewWorkbenchDemo.java  "
                                    + dir + "/demo/  ")
                            && text.indexOf("ReviewWorkbenchDemo.java") < text.indexOf(dir + "/demo/")
                            && (text.contains("MODIFIED") || text.contains("已修改"))
                            && text.contains("+1") && text.contains("-1")
                            && (text.contains("1 hunk(s)") || text.contains("1 处"))));
            assertFalse("even wide rows stay file-level only: " + rows,
                    rows.stream().anyMatch(text -> text.contains(":L")));

            // Flat mode removes directory rows. Narrow shows base names; wide shows full relative paths.
            panel.applyResponsiveLayout(360);
            panel.setTreeMode(false);
            rows = panel.displayedRowTexts();
            assertEquals("flat mode must show exactly the two files", 2, rows.size());
            assertFalse(rows.contains(compactDirectory));
            assertTrue(rows.contains("ReviewWorkbenchDemo.java"));
            assertTrue(rows.contains("OtherDemo.java"));
            panel.applyResponsiveLayout(800);
            rows = panel.displayedRowTexts();
            assertTrue("wide flat rows show filename first, then the light parent directory: " + rows,
                    rows.stream().anyMatch(text -> text.startsWith("ReviewWorkbenchDemo.java  "
                                    + dir + "/demo/  ")
                            && text.indexOf("ReviewWorkbenchDemo.java") < text.indexOf(dir + "/demo/")
                            && text.contains("+1") && text.contains("-1")));
            assertTrue(rows.stream().anyMatch(text -> text.startsWith("OtherDemo.java  "
                    + dir + "/demo/  ")));

            // Switch back to the default directory tree before exercising selected-file actions.
            panel.applyResponsiveLayout(360);
            panel.setTreeMode(true);
            assertTrue(panel.displayedRowTexts().contains(compactDirectory));

            // Git-style collapsing: the whole subtree collapses to the compact directory row,
            // and the collapsed state survives a model rebuild (tree -> flat -> tree).
            assertTrue("collapse is available in tree mode", collapse.isEnabled());
            assertTrue("expand is available in tree mode", expand.isEnabled());
            collapse.doClick();
            rows = panel.displayedRowTexts();
            assertEquals("collapsed directory subtree must occupy exactly one row: " + rows,
                    List.of(compactDirectory), rows);
            panel.setTreeMode(false);
            assertFalse("collapse has no effect in flat mode", collapse.isEnabled());
            panel.setTreeMode(true);
            assertEquals("user-collapsed directory must stay collapsed after rebuilding the model",
                    List.of(compactDirectory), panel.displayedRowTexts());
            expand.doClick();
            rows = panel.displayedRowTexts();
            assertTrue("expand restores the directory row", rows.contains(compactDirectory));
            assertTrue("expand restores pending files", rows.contains("ReviewWorkbenchDemo.java"));
            assertTrue(rows.contains("OtherDemo.java"));

            assertFalse("save/cancel buttons stay disabled until a file row is selected", saveFile.isEnabled());
            assertFalse(cancelFile.isEnabled());
            assertTrue("first pending file must be selectable in the tree", panel.selectFile(firstPath));
            assertTrue("file-level save becomes enabled for the selection", saveFile.isEnabled());
            assertTrue("file-level cancel becomes enabled for the selection", cancelFile.isEnabled());
            saveFile.doClick();
            assertNull("confirming the selected file must resolve only that file", service.getStateForPath(firstPath));
            assertNotNull("the other pending file must remain", service.getStateForPath(secondPath));
            assertFalse("selection/actions clear after the file leaves the queue", saveFile.isEnabled());
            rows = panel.displayedRowTexts();
            assertFalse("confirmed file disappears from the list: " + rows,
                    rows.stream().anyMatch(text -> text.contains("ReviewWorkbenchDemo.java")));
            assertTrue(rows.stream().anyMatch(text -> text.contains("OtherDemo.java")));

            assertTrue(panel.selectFile(secondPath));
            cancelFile.doClick();
            assertNull("cancelling the selected file must resolve it", service.getStateForPath(secondPath));
            assertEquals("cancel restores only the selected file's baseline", secondBaseline, readText(second));
            assertTrue("empty list has no stale rows", panel.displayedRowTexts().isEmpty());
            assertFalse("all-file actions disable when nothing remains", saveAll.isEnabled());
            assertFalse(cancelAll.isEnabled());
        } finally {
            panel.dispose();
            service.acceptAll();
        }
    }

    public void testMasterSwitchShowsDisabledPanelAndReenableRestoresTree() throws Exception {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        ReviewToolWindowPanel panel = new ReviewToolWindowPanel(getProject());
        assertNotNull(service);
        assertNotNull(settings);
        try {
            settings.setPluginEnabled(false);
            service.onPluginEnabledChanged(false);
            assertTrue("disabled master switch must replace the file tree with a clear disabled state",
                    panel.isDisabledStateVisible());
            assertTrue(panel.displayedRowTexts().isEmpty());
            JButton saveAll = findButton(panel, "Save All", "确认保存全部");
            assertNotNull(saveAll);
            assertFalse("review actions are disabled with the master switch", saveAll.isEnabled());
            JButton enable = findButton(panel, "Enable Plugin", "启用插件");
            assertNotNull("disabled state must offer a direct re-enable action", enable);
            enable.doClick();
            assertTrue("re-enable button turns the persisted master switch back on", settings.isPluginEnabled());
            assertFalse("file tree/empty state replaces the disabled panel", panel.isDisabledStateVisible());

            String dir = "switch-" + UUID.randomUUID().toString().substring(0, 8);
            String original = "class EnabledAgain {\n    int value = 1;\n}\n";
            VirtualFile file = createFile(dir + "/EnabledAgain.java",
                    "class EnabledAgain {\n    int value = 2;\n}\n");
            service.captureBaselineForContent(file.getPath(), original);
            service.markFileChanged(file.getPath());
            service.flushPendingChanges();
            assertNotNull("tracking resumes immediately after re-enable", service.getStateForPath(file.getPath()));
            List<String> rows = panel.displayedRowTexts();
            assertTrue("file list resumes after re-enable: " + rows, rows.contains("EnabledAgain.java"));
        } finally {
            settings.setPluginEnabled(true);
            service.onPluginEnabledChanged(true);
            panel.dispose();
            service.acceptAll();
        }
    }

    public void testToolWindowHeaderSwitchTurnsPluginOffAndOnDirectly() {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        ReviewToolWindowPanel panel = new ReviewToolWindowPanel(getProject());
        try {
            JCheckBox enabled = findCheckBox(panel, "启用", "Enabled");
            assertNotNull("tool window header must expose a direct master switch", enabled);
            assertTrue("tool-window switch starts checked because the plugin is enabled by default",
                    enabled.isSelected());

            enabled.doClick();
            assertFalse("unchecking in the tool window persists the master switch as off",
                    settings.isPluginEnabled());
            assertFalse("service is suspended immediately from the tool-window switch",
                    service.isPluginEnabled());
            assertFalse("the checkbox reflects the off state", enabled.isSelected());
            assertTrue("unchecking shows the disabled panel inside the tool window",
                    panel.isDisabledStateVisible());
            assertTrue("the disabled tool window must not list pending files", panel.displayedRowTexts().isEmpty());

            enabled.doClick();
            assertTrue("rechecking in the tool window persists the master switch as on",
                    settings.isPluginEnabled());
            assertTrue("service resumes immediately from the tool-window switch", service.isPluginEnabled());
            assertTrue("the checkbox reflects the on state", enabled.isSelected());
            assertFalse("rechecking leaves the disabled panel", panel.isDisabledStateVisible());
        } finally {
            settings.setPluginEnabled(true);
            service.onPluginEnabledChanged(true);
            panel.dispose();
            service.acceptAll();
        }
    }

    private VirtualFile createFile(String relativePath, String content) throws IOException {
        VirtualFile root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
        assertNotNull(root);
        VirtualFile file = ApplicationManager.getApplication().runWriteAction(
                (com.intellij.openapi.util.ThrowableComputable<VirtualFile, IOException>) () -> {
                    VirtualFile parent = root;
                    String[] segments = relativePath.split("/");
                    for (int i = 0; i < segments.length - 1; i++) {
                        VirtualFile next = parent.findChild(segments[i]);
                        if (next == null) {
                            next = parent.createChildDirectory(this, segments[i]);
                        }
                        parent = next;
                    }
                    String name = segments[segments.length - 1];
                    VirtualFile child = parent.findChild(name);
                    if (child == null) {
                        child = parent.createChildData(this, name);
                    }
                    VfsUtil.saveText(child, content);
                    return child;
                }
        );
        assertNotNull(file);
        return file;
    }

    private static String readText(VirtualFile file) throws Exception {
        return Files.readString(Path.of(file.getPath()), StandardCharsets.UTF_8);
    }

    private static JButton findButton(Container root, String... labels) {
        List<JButton> buttons = new ArrayList<>();
        collectButtons(root, buttons);
        for (JButton button : buttons) {
            for (String label : labels) {
                if (label.equals(button.getText())) {
                    return button;
                }
            }
        }
        return null;
    }

    private static JCheckBox findCheckBox(Container root, String... labels) {
        if (root instanceof JCheckBox) {
            String text = ((JCheckBox) root).getText();
            for (String label : labels) {
                if (label.equals(text)) {
                    return (JCheckBox) root;
                }
            }
        }
        for (Component child : root.getComponents()) {
            if (child instanceof Container) {
                JCheckBox found = findCheckBox((Container) child, labels);
                if (found != null) {
                    return found;
                }
            } else if (child instanceof JCheckBox) {
                String text = ((JCheckBox) child).getText();
                for (String label : labels) {
                    if (label.equals(text)) {
                        return (JCheckBox) child;
                    }
                }
            }
        }
        return null;
    }

    private static void collectButtons(Component component, List<JButton> buttons) {
        if (component instanceof JButton) {
            buttons.add((JButton) component);
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                collectButtons(child, buttons);
            }
        }
    }
}
