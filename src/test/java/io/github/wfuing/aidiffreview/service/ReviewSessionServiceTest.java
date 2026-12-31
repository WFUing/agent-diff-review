package io.github.wfuing.aidiffreview.service;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.wfuing.aidiffreview.model.ChangeKind;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

public class ReviewSessionServiceTest extends BasePlatformTestCase {
    private ReviewSessionService service;
    private VirtualFile root;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        service = ReviewSessionService.getInstance(getProject());
        assertNotNull("ReviewSessionService project service must be registered", service);
        root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
        assertNotNull(root);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (service != null) {
                service.acceptAll();
            }
        } finally {
            super.tearDown();
        }
    }

    public void testExternalModificationThenAcceptOneHunkAndRejectTheOther() throws Exception {
        String original = "line-1\nline-2\nline-3\nline-4\nline-5\n";
        String modified = "line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n";
        VirtualFile file = createFile("demo.txt", original);
        String path = file.getPath();
        service.captureBaselineForContent(path, original);

        writeFile(file, modified);
        service.markFileChanged(path);
        service.flushPendingChanges();

        FileReviewState state = service.getStateForPath(path);
        assertNotNull("modified file should enter review", state);
        assertEquals(ChangeKind.MODIFIED, state.getChangeKind());
        assertEquals(2, state.getHunks().size());
        assertEquals(2, state.getTotalAddedLines());
        assertEquals(2, state.getTotalDeletedLines());

        service.acceptHunk(path, 0);
        state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals("accepted hunk should advance the baseline", "line-1\nCHANGED-2\nline-3\nline-4\nline-5\n", state.getBaselineContent());
        assertEquals("accepting must not rewrite the working file", modified, getFileText(file));
        assertEquals("only the unaccepted hunk remains", 1, state.getHunks().size());

        while (service.getStateForPath(path) != null) {
            FileReviewState pending = service.getStateForPath(path);
            service.rejectHunk(path, pending.getHunks().get(0).getIndex());
        }
        assertNull("all changes resolved", service.getStateForPath(path));
        assertEquals("reject restores only the remaining hunk", "line-1\nCHANGED-2\nline-3\nline-4\nline-5\n", getFileText(file));
    }

    public void testAcceptFileKeepsContentAndClearsReview() throws Exception {
        String original = "a\nb\n";
        String modified = "a\nB\n";
        VirtualFile file = createFile("accept.txt", original);
        service.captureBaselineForContent(file.getPath(), original);
        writeFile(file, modified);
        service.markFileChanged(file.getPath());
        service.flushPendingChanges();
        assertNotNull(service.getStateForPath(file.getPath()));

        service.acceptFile(file.getPath());

        assertNull(service.getStateForPath(file.getPath()));
        assertEquals(modified, getFileText(file));

        service.markFileChanged(file.getPath());
        service.flushPendingChanges();
        assertNull("accepted content is the new clean baseline", service.getStateForPath(file.getPath()));
    }

    public void testRejectingLastHunkOfNewFileDeletesTheFile() throws Exception {
        VirtualFile file = createFile("NewFile.java", "class NewFile {\n}\n");
        String path = file.getPath();
        service.captureBaselineForContent(path, "");
        service.markFileCreated(path);
        service.flushPendingChanges();

        FileReviewState state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals(ChangeKind.ADDED, state.getChangeKind());
        assertEquals(2, state.getTotalAddedLines());
        assertEquals(0, state.getTotalDeletedLines());

        while (service.getStateForPath(path) != null) {
            FileReviewState pending = service.getStateForPath(path);
            service.rejectHunk(path, pending.getHunks().get(0).getIndex());
        }

        assertNull(service.getStateForPath(path));
        assertFalse("new file must not remain as an empty leftover", Files.exists(Path.of(path)));
    }

    public void testRejectDeletedFileRestoresOriginalContent() throws Exception {
        VirtualFile file = createFile("Restore.java", "class Restore {}\n");
        String path = file.getPath();
        service.captureBaselineForContent(path, "class Restore {}\n");
        deleteFile(file);
        service.markFileDeleted(path);
        service.flushPendingChanges();

        FileReviewState state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals(ChangeKind.DELETED, state.getChangeKind());

        service.rejectFile(path);

        assertNull(service.getStateForPath(path));
        assertTrue("file should be restored", Files.exists(Path.of(path)));
        assertEquals("class Restore {}\n", Files.readString(Path.of(path), StandardCharsets.UTF_8));
    }

    public void testRejectingRenamedFileRestoresOldPath() throws Exception {
        VirtualFile original = createFile("OldName.java", "class OldName {}\n");
        String oldPath = original.getPath();
        service.captureBaselineForContent(oldPath, "class OldName {}\n");
        String newPath = getProject().getBasePath() + "/NewName.java";

        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                original.rename(this, "NewName.java");
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        service.markPathRenamed(oldPath, newPath);
        service.flushPendingChanges();

        FileReviewState newState = service.getStateForPath(newPath);
        FileReviewState oldState = service.getStateForPath(oldPath);
        assertNotNull("renamed copy should be reviewable as an addition", newState);
        assertEquals(ChangeKind.ADDED, newState.getChangeKind());
        assertNotNull("old path should be reviewable as a deletion", oldState);
        assertEquals(ChangeKind.DELETED, oldState.getChangeKind());

        service.rejectFile(newPath);
        service.rejectFile(oldPath);

        assertTrue(service.getReviewStates().isEmpty());
        assertFalse("renamed copy is removed", Files.exists(Path.of(newPath)));
        assertTrue("original file is restored", Files.exists(Path.of(oldPath)));
        assertEquals("class OldName {}\n", Files.readString(Path.of(oldPath), StandardCharsets.UTF_8));
    }

    public void testBuildOutputsAndOutsidePathsAreIgnored() throws Exception {
        VirtualFile buildDir = createDirectory(root, "build");
        VirtualFile generated = createFile(buildDir, "Generated.java", "generated\n");
        service.captureBaselineForContent(generated.getPath(), "generated\n");
        writeFile(generated, "changed-generated\n");
        service.markFileChanged(generated.getPath());
        service.markFileChanged("/tmp/outside-project/AiDiffReview.txt");
        service.flushPendingChanges();

        assertTrue(service.getReviewStates().isEmpty());
    }

    public void testGitHeadIsUsedAsFirstBaselineForTrackedFile() throws Exception {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        boolean previousWatch = settings.isWatchExternalChanges();
        try {
            settings.setWatchExternalChanges(false);
            VirtualFile file = createFile("Tracked.java", "class Tracked { int value = 1; }\n");
            runGit("init");
            runGit("config", "user.email", "ai-diff-review-test@example.invalid");
            runGit("config", "user.name", "Agent Diff Review Test");
            runGit("add", "Tracked.java");
            runGit("commit", "-m", "initial");

            String modified = "class Tracked { int value = 2; }\n";
            writeFile(file, modified);
            service.flushPendingChanges();
            assertTrue(service.getReviewStates().isEmpty());
            assertEquals("HEAD snapshot from CLI",
                    "class Tracked { int value = 1; }\n",
                    service.readGitHeadViaCli(file.getPath(), StandardCharsets.UTF_8));

            settings.setWatchExternalChanges(true);
            service.captureBaselineIfAbsent(file);
            service.flushPendingChanges();

            FileReviewState state = service.getStateForPath(file.getPath());
            assertNotNull("first-seen tracked file with local changes should be reviewable", state);
            assertEquals("class Tracked { int value = 1; }\n", state.getBaselineContent());
            assertEquals(modified, state.getCurrentContent());
            assertEquals(1, state.getHunks().size());
            assertEquals(ChangeKind.MODIFIED, state.getChangeKind());
        } finally {
            settings.setWatchExternalChanges(previousWatch);
        }
    }

    public void testRestartRescanRestoresPendingChangesFromPersistedBaseline() throws Exception {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(getProject());
        assertNotNull(settings);
        boolean previousWatch = settings.isWatchExternalChanges();
        ReviewSessionService restarted = null;
        try {
            VirtualFile file = createFile("Startup.java", "class Startup { int value = 1; }\n");
            String original = "class Startup { int value = 1; }\n";
            service.captureBaselineForContent(file.getPath(), original);

            // Simulate edits made while the IDE was closed: watcher is off and no in-memory state
            // receives the VFS event.
            settings.setWatchExternalChanges(false);
            service.flushPendingChanges();
            writeFile(file, "class Startup { int value = 42; }\n");
            service.flushPendingChanges();
            assertNull(service.getStateForPath(file.getPath()));

            settings.setWatchExternalChanges(true);
            restarted = new ReviewSessionService(getProject());
            restarted.refreshTrackedFiles();

            FileReviewState restored = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                restored = restarted.getStateForPath(file.getPath());
                if (restored != null) {
                    break;
                }
                Thread.sleep(50);
            }
            assertNotNull("startup rescan should recover changes made while the IDE was closed", restored);
            assertEquals(original, restored.getBaselineContent());
            assertEquals("class Startup { int value = 42; }\n", restored.getCurrentContent());
        } finally {
            settings.setWatchExternalChanges(previousWatch);
            if (restarted != null) {
                restarted.dispose();
            }
        }
    }

    public void testCommittedAgentChangeAutoResolvesAndExposesMergedFileName() throws Exception {
        String original = "class Merged { int value = 1; }\n";
        String updated = "class Merged { int value = 2; }\n";
        VirtualFile file = createFile("Merged.java", original);
        runGit("init");
        runGit("config", "user.email", "agent-diff-review-test@example.invalid");
        runGit("config", "user.name", "Agent Diff Review Test");
        runGit("add", "Merged.java");
        runGit("commit", "-qm", "initial");

        service.captureBaselineForContent(file.getPath(), original);
        writeFile(file, updated);
        service.markFileChanged(file.getPath());
        service.flushPendingChanges();
        assertNotNull("agent edit should be pending before commit", service.getStateForPath(file.getPath()));

        runGit("add", "Merged.java");
        runGit("commit", "-qm", "agent changes merged");
        service.reconcileWithGitNow();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (service.getStateForPath(file.getPath()) != null && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }

        assertNull("committed change should no longer be pending", service.getStateForPath(file.getPath()));
        assertEquals(updated, AiDiffReviewSettings.getInstance(getProject()).getBaseline(file.getPath()));
        assertNotNull(service.getLastGitResolution());
        assertTrue(service.getLastGitResolution().getFiles().contains("Merged.java"));
        ReviewSessionService.GitResolvedFile detail = service.getLastGitResolution().getResolved().get(0);
        assertEquals("L1", detail.getLineRanges().get(0));
        assertEquals(1, detail.getAddedLines());
        assertEquals(1, detail.getDeletedLines());
        assertEquals(0, detail.getRemainingHunks());
    }

    public void testPartialGitCommitResolvesOnlyCommittedLinesAndKeepsOtherLinePending() throws Exception {
        String original = "line-1\nline-2\nline-3\nline-4\nline-5\n";
        String committedHead = "line-1\nCHANGED-2\nline-3\nline-4\nline-5\n";
        String allWorktreeChanges = "line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n";
        VirtualFile file = createFile("Partial.java", original);
        runGit("init");
        runGit("config", "user.email", "agent-diff-review-test@example.invalid");
        runGit("config", "user.name", "Agent Diff Review Test");
        runGit("add", "Partial.java");
        runGit("commit", "-qm", "initial");

        service.captureBaselineForContent(file.getPath(), original);
        writeFile(file, committedHead);
        runGit("add", "Partial.java");
        runGit("commit", "-qm", "partial agent change");
        writeFile(file, allWorktreeChanges);
        service.markFileChanged(file.getPath());
        service.flushPendingChanges();
        assertEquals(2, service.getStateForPath(file.getPath()).getHunks().size());

        service.reconcileWithGitNow();
        FileReviewState remaining = service.getStateForPath(file.getPath());
        assertNotNull("uncommitted changed line must stay pending", remaining);
        assertEquals(committedHead, remaining.getBaselineContent());
        assertEquals(1, remaining.getHunks().size());
        assertEquals(3, remaining.getHunks().get(0).getCurrentStartLine());
        assertEquals("CHANGED-4\n", remaining.getHunks().get(0).getAddedLines().get(0));

        ReviewSessionService.GitResolvedFile detail = service.getLastGitResolution().getResolved().get(0);
        assertEquals("Partial.java", detail.getRelativePath());
        assertEquals("L2", detail.getLineRanges().get(0));
        assertEquals(1, detail.getAddedLines());
        assertEquals(1, detail.getDeletedLines());
        assertEquals(1, detail.getRemainingHunks());
    }

    public void testUnsavedEditorEditsCanBeConfirmedAndReverted() throws Exception {
        String original = "class EditorDraft { int value = 1; }\n";
        String edited = "class EditorDraft { int value = 2; }\n";
        String secondEdit = "class EditorDraft { int value = 3; }\n";
        VirtualFile file = createFile("EditorDraft.java", original);
        myFixture.openFileInEditor(file);
        Document document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(document);
        String path = file.getPath();
        service.captureBaselineForContent(path, original);

        ApplicationManager.getApplication().runWriteAction(() -> document.setText(edited));
        service.updateDraftContent(path, document.getText());
        FileReviewState draftState = service.getStateForPath(path);
        assertNotNull("unsaved editor edit should become pending", draftState);
        assertEquals(edited, draftState.getCurrentContent());
        assertEquals("draft must remain unsaved before confirm", original, Files.readString(Path.of(path), StandardCharsets.UTF_8));

        // Confirm & Save persists the draft to disk and advances baseline.
        service.acceptFile(path);
        assertNull(service.getStateForPath(path));
        assertEquals(edited, Files.readString(Path.of(path), StandardCharsets.UTF_8));
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        assertEquals(edited, AiDiffReviewSettings.getInstance(getProject()).getBaseline(path));

        // Another manual edit is tracked live, and Cancel/Revert restores the accepted baseline.
        ApplicationManager.getApplication().runWriteAction(() -> document.setText(secondEdit));
        service.updateDraftContent(path, document.getText());
        assertNotNull(service.getStateForPath(path));
        service.rejectFile(path);
        assertNull(service.getStateForPath(path));
        assertEquals(edited, Files.readString(Path.of(path), StandardCharsets.UTF_8));
    }

    private void runGit(String... args) throws Exception {
        String[] command = new String[args.length + 3];
        command[0] = "git";
        command[1] = "-C";
        command[2] = getProject().getBasePath();
        System.arraycopy(args, 0, command, 3, args.length);
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        String output;
        try (var in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue("git " + String.join(" ", args) + " failed: " + output, process.waitFor(15, TimeUnit.SECONDS));
        assertEquals("git " + String.join(" ", args) + " failed: " + output, 0, process.exitValue());
    }

    private VirtualFile createFile(String name, String content) throws Exception {
        return createFile(root, name, content);
    }

    private VirtualFile createFile(VirtualFile parent, String name, String content) throws Exception {
        VirtualFile[] holder = new VirtualFile[1];
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VirtualFile child = parent.findChild(name);
                if (child == null) {
                    child = parent.createChildData(this, name);
                }
                VfsUtil.saveText(child, content);
                holder[0] = child;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertNotNull(holder[0]);
        return holder[0];
    }

    private VirtualFile createDirectory(VirtualFile parent, String name) {
        VirtualFile[] holder = new VirtualFile[1];
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VirtualFile child = parent.findChild(name);
                if (child == null) {
                    child = parent.createChildDirectory(this, name);
                }
                holder[0] = child;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertNotNull(holder[0]);
        return holder[0];
    }

    private void writeFile(VirtualFile file, String content) throws Exception {
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VfsUtil.saveText(file, content);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private void deleteFile(VirtualFile file) throws Exception {
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                file.delete(this);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static String getFileText(VirtualFile file) throws Exception {
        return ReadAction.compute(() -> {
            try {
                return new String(file.contentsToByteArray(), file.getCharset());
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }
}
