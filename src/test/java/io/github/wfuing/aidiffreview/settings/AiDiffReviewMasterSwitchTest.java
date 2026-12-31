package io.github.wfuing.aidiffreview.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;

import javax.swing.JCheckBox;
import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.util.UUID;

/**
 * Verifies the persisted master switch gates the review session, Git polling-facing state and
 * the settings UI, and that re-enabling resynchronizes tracked files.
 */
public class AiDiffReviewMasterSwitchTest extends BasePlatformTestCase {
    public void testMasterSwitchSuspendsReviewAndResumesFromBaseline() throws Exception {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        assertNotNull(service);
        assertNotNull(settings);
        assertTrue("master switch must default to enabled", settings.isPluginEnabled());
        try {
            VirtualFile root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
            assertNotNull(root);
            String name = "MasterSwitchDemo-" + UUID.randomUUID() + ".java";
            String original = "class MasterSwitchDemo {\n    int value = 1;\n}\n";
            String enabledEdit = "class MasterSwitchDemo {\n    int value = 2;\n}\n";
            String disabledEdit = "class MasterSwitchDemo {\n    int value = 3;\n}\n";
            VirtualFile file = write(root, name, enabledEdit);
            String path = file.getPath();

            service.captureBaselineForContent(path, original);
            service.markFileChanged(path);
            service.flushPendingChanges();
            assertNotNull("enabled plugin tracks the first edit", service.getStateForPath(path));

            settings.setPluginEnabled(false);
            service.onPluginEnabledChanged(false);
            assertFalse("settings master switch is off", settings.isPluginEnabled());
            assertFalse("service reports disabled", service.isPluginEnabled());
            assertNull("disabled plugin hides pending state from the UI", service.getStateForPath(path));
            assertTrue("disabled plugin exposes no review states", service.getReviewStates().isEmpty());
            assertEquals("status bar count is zero while disabled", 0, service.getPendingFileCount());
            assertFalse(service.hasPendingChanges());

            // Agent/editor activity while disabled must not be recorded or change baselines.
            write(file, disabledEdit);
            service.markFileChanged(path);
            service.flushPendingChanges();
            service.updateDraftContent(path, disabledEdit);
            service.captureCheckpoint();
            service.syncFromGit();
            assertNull(service.getStateForPath(path));
            assertEquals("checkpoint must be a no-op while disabled", original, settings.getBaseline(path));

            settings.setPluginEnabled(true);
            service.onPluginEnabledChanged(true);
            service.flushPendingChanges();
            FileReviewState resumed = service.getStateForPath(path);
            assertNotNull("re-enabling restores tracking from the preserved baseline", resumed);
            assertEquals("baseline was preserved while the plugin was disabled", original, resumed.getBaselineContent());
            assertTrue("re-enable rescan observes the edit made while disabled",
                    resumed.getCurrentContent().contains("value = 3"));
            assertEquals("all edits since the baseline are pending as one replace block",
                    1, resumed.getHunks().size());
        } finally {
            settings.setPluginEnabled(true);
            service.onPluginEnabledChanged(true);
            service.acceptAll();
        }
    }

    public void testSettingsPanelExposesMasterSwitchAndAppliesIt() {
        ReviewSessionService service = ReviewSessionService.getInstance(getProject());
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        AiDiffReviewConfigurable configurable = new AiDiffReviewConfigurable(getProject());
        JComponent component = configurable.createComponent();
        try {
            JCheckBox master = findCheckBox(component, "master switch");
            assertNotNull("master switch checkbox must be present in Settings > Tools", master);
            assertTrue("master switch reflects default enabled state", master.isSelected());
            master.setSelected(false);
            assertTrue("unchecking the master switch marks settings dirty", configurable.isModified());
            configurable.apply();
            assertFalse(settings.isPluginEnabled());
            assertFalse("applying the checkbox suspends the service", service.isPluginEnabled());

            master.setSelected(true);
            configurable.apply();
            assertTrue(settings.isPluginEnabled());
            assertTrue("rechecking resumes the service", service.isPluginEnabled());
            configurable.reset();
            assertTrue(master.isSelected());
        } finally {
            settings.setPluginEnabled(true);
            service.onPluginEnabledChanged(true);
        }
    }

    private VirtualFile write(VirtualFile root, String name, String content) throws IOException {
        VirtualFile file = ApplicationManager.getApplication().runWriteAction(
                (com.intellij.openapi.util.ThrowableComputable<VirtualFile, IOException>) () -> {
                    VirtualFile child = root.findChild(name);
                    if (child == null) {
                        child = root.createChildData(this, name);
                    }
                    VfsUtil.saveText(child, content);
                    return child;
                }
        );
        assertNotNull(file);
        return file;
    }

    private static void write(VirtualFile file, String content) {
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VfsUtil.saveText(file, content);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static JCheckBox findCheckBox(Component root, String textFragment) {
        if (root instanceof JCheckBox) {
            String text = ((JCheckBox) root).getText();
            if (text != null && text.contains(textFragment)) {
                return (JCheckBox) root;
            }
        }
        if (root instanceof Container) {
            for (Component child : ((Container) root).getComponents()) {
                JCheckBox found = findCheckBox(child, textFragment);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
