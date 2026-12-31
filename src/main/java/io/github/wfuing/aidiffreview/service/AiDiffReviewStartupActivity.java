package io.github.wfuing.aidiffreview.service;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import io.github.wfuing.aidiffreview.editor.EditorDiffDecorationManager;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Wires VFS and editor listeners to the review session on project startup.
 */
public final class AiDiffReviewStartupActivity implements StartupActivity.DumbAware {
    @Override
    public void runActivity(@NotNull Project project) {
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service == null) {
            return;
        }
        // The decoration manager is a lazy project service. Instantiate it eagerly during
        // startup so editor listeners and the service -> editor refresh bridge are always live,
        // even if the user never opens the tool window or presses Refresh.
        EditorDiffDecorationManager.getInstance(project);

        // 1. Listen to VFS events (external file changes from Codex / Claude Code / etc.)
        ApplicationManager.getApplication().getMessageBus()
                .connect(project)
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        for (VFileEvent event : events) {
                            try {
                                handleVfsEvent(service, event);
                            } catch (Throwable ignored) {
                                // Ignore individual event errors.
                            }
                        }
                    }
                });

        // 2. Capture baseline when files are opened, so later external changes can be diffed
        project.getMessageBus()
                .connect(project)
                .subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
                    @Override
                    public void fileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
                        service.captureBaselineIfAbsent(file);
                    }
                });

        // 3. Manual edits in the main editor become reviewable immediately, even before saving.
        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(@NotNull DocumentEvent event) {
                try {
                    Document document = event.getDocument();
                    VirtualFile file = FileDocumentManager.getInstance().getFile(document);
                    if (file != null && !file.isDirectory()) {
                        service.updateDraftContent(file.getPath(), document.getText());
                    }
                } catch (Throwable ignored) {
                    // Document events must never interfere with typing.
                }
            }
        }, project);

        // 4. Capture baselines for already-open files (e.g. restored editors)
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                return;
            }
            VirtualFile[] openFiles = FileEditorManager.getInstance(project).getOpenFiles();
            for (VirtualFile file : openFiles) {
                service.captureBaselineIfAbsent(file);
            }
            // Restore pending review items for files that changed while the IDE was closed.
            service.rescanTrackedFiles();
        });
    }

    private static void handleVfsEvent(ReviewSessionService service, VFileEvent event) {
        if (event instanceof VFileContentChangeEvent) {
            VirtualFile file = ((VFileContentChangeEvent) event).getFile();
            if (file != null && !file.isDirectory()) {
                service.markFileChanged(file.getPath());
            }
        } else if (event instanceof VFileCreateEvent) {
            VFileCreateEvent createEvent = (VFileCreateEvent) event;
            if (createEvent.isDirectory()) {
                return;
            }
            VirtualFile file = createEvent.getFile();
            String path = file != null ? file.getPath() : createEvent.getPath();
            if (path != null) {
                service.markFileCreated(path);
            }
        } else if (event instanceof VFileDeleteEvent) {
            VirtualFile file = ((VFileDeleteEvent) event).getFile();
            if (file != null && !file.isDirectory()) {
                service.markFileDeleted(file.getPath());
            }
        } else if (event instanceof VFilePropertyChangeEvent) {
            VFilePropertyChangeEvent propEvent = (VFilePropertyChangeEvent) event;
            VirtualFile file = propEvent.getFile();
            if (file != null && !file.isDirectory()) {
                String oldPath = propEvent.getOldPath();
                String newPath = propEvent.getNewPath();
                // Any property change that moves the path is handled as a rename. This avoids
                // depending on the experimental isRename() API and ignores charset/writable changes.
                if (oldPath != null && newPath != null && !oldPath.equals(newPath)) {
                    service.markPathRenamed(oldPath, newPath);
                }
            }
        } else if (event instanceof VFileMoveEvent) {
            VFileMoveEvent moveEvent = (VFileMoveEvent) event;
            VirtualFile file = moveEvent.getFile();
            if (file != null && !file.isDirectory()) {
                String oldPath = moveEvent.getOldPath();
                String newPath = moveEvent.getNewPath();
                if (oldPath != null && newPath != null && !oldPath.equals(newPath)) {
                    service.markPathRenamed(oldPath, newPath);
                }
            }
        }
    }
}
