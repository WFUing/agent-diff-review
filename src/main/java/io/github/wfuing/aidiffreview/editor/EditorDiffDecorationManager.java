package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayProperties;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseListener;
import com.intellij.openapi.editor.event.EditorMouseMotionListener;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotifications;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;

import java.awt.Point;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders inline Agent diff overlays inside text editors:
 *  - green range highlight for added/modified lines
 *  - block inlays showing deleted lines and a change summary
 *  - inline Confirm / Revert pills directly after each changed line
 *  - error stripes in the editor scrollbar
 */
public class EditorDiffDecorationManager implements Disposable {
    private final Project project;
    private final Map<Editor, EditorOverlay> overlays = new IdentityHashMap<>();
    private volatile boolean refreshing;

    private final EditorMouseListener mouseListener = new EditorMouseListener() {
        @Override
        public void mousePressed(EditorMouseEvent event) {
            if (event.isConsumed()) {
                return;
            }
            Editor editor = event.getEditor();
            if (editor.getProject() != project) {
                return;
            }
            MouseEvent mouseEvent = event.getMouseEvent();
            if (mouseEvent == null || !javax.swing.SwingUtilities.isLeftMouseButton(mouseEvent)) {
                return;
            }
            Point point = mouseEvent.getPoint();
            Inlay<?> inlay = editor.getInlayModel().getElementAt(point);
            if (inlay == null || !(inlay.getRenderer() instanceof LineInlineActionRenderer)) {
                return;
            }
            LineInlineActionRenderer renderer = (LineInlineActionRenderer) inlay.getRenderer();
            if (renderer.isOverConfirm(inlay, point)) {
                event.consume();
                renderer.triggerConfirm();
            } else if (renderer.isOverRevert(inlay, point)) {
                event.consume();
                renderer.triggerRevert();
            }
        }

        @Override
        public void mouseExited(EditorMouseEvent event) {
            clearHover(event.getEditor());
        }
    };

    private final EditorMouseMotionListener mouseMotionListener = new EditorMouseMotionListener() {
        @Override
        public void mouseMoved(EditorMouseEvent event) {
            Editor editor = event.getEditor();
            if (editor.getProject() != project) {
                return;
            }
            MouseEvent mouseEvent = event.getMouseEvent();
            if (mouseEvent == null) {
                return;
            }
            Point point = mouseEvent.getPoint();
            Inlay<?> inlay = editor.getInlayModel().getElementAt(point);
            if (inlay != null && inlay.getRenderer() instanceof LineInlineActionRenderer) {
                LineInlineActionRenderer renderer = (LineInlineActionRenderer) inlay.getRenderer();
                if (renderer.updateHover(inlay, point)) {
                    inlay.repaint();
                }
            }
            // Reset hover state for other inline action inlays in this editor.
            EditorOverlay overlay = overlays.get(editor);
            if (overlay != null) {
                for (Inlay<LineInlineActionRenderer> other : overlay.actionInlays) {
                    if (other != inlay && other.isValid()) {
                        LineInlineActionRenderer otherRenderer = other.getRenderer();
                        boolean wasHover = otherRenderer.isHovered();
                        otherRenderer.clearHover();
                        if (wasHover) {
                            other.repaint();
                        }
                    }
                }
            }
        }
    };

    private final EditorFactoryListener editorFactoryListener = new EditorFactoryListener() {
        @Override
        public void editorCreated(EditorFactoryEvent event) {
            Editor editor = event.getEditor();
            if (editor.getProject() != project || editor.isViewer() || editor.isOneLineMode()) {
                return;
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                if (!editor.isDisposed() && belongsToProject(editor)) {
                    registerEditorHooks(editor);
                    refreshEditor(editor);
                }
            });
        }

        @Override
        public void editorReleased(EditorFactoryEvent event) {
            Editor editor = event.getEditor();
            if (editor.getProject() != project) {
                return;
            }
            ApplicationManager.getApplication().invokeLater(() -> disposeOverlay(editor));
        }
    };

    public EditorDiffDecorationManager(Project project) {
        this.project = project;
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service != null) {
            service.addListener(this::refreshAll);
        }
        EditorFactory.getInstance().addEditorFactoryListener(editorFactoryListener, this);
        EditorFactory.getInstance().getEventMulticaster().addEditorMouseListener(mouseListener, this);
        EditorFactory.getInstance().getEventMulticaster().addEditorMouseMotionListener(mouseMotionListener, this);
        // The service may be created after editors are already open (for example from the
        // tool window). Decorate those existing editors immediately instead of waiting for a
        // future editorCreated event or a manual Refresh click.
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) {
                refreshAll();
            }
        });
    }

    public static EditorDiffDecorationManager getInstance(Project project) {
        return project.getService(EditorDiffDecorationManager.class);
    }

    private boolean belongsToProject(Editor editor) {
        VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
        if (file == null) {
            return false;
        }
        String base = project.getBasePath();
        return base != null && file.getPath().startsWith(base);
    }

    private void registerEditorHooks(Editor editor) {
        if (!overlays.containsKey(editor)) {
            // Mouse hooks are global; overlay entry is created on refresh.
            overlays.put(editor, new EditorOverlay());
        }
    }

    /**
     * Refreshes overlays for all editors in this project.
     */
    public void refreshAll() {
        if (project.isDisposed()) {
            return;
        }
        Runnable task = () -> {
            if (refreshing) {
                return;
            }
            refreshing = true;
            try {
                for (Editor editor : EditorFactory.getInstance().getAllEditors()) {
                    if (editor.getProject() != project) {
                        continue;
                    }
                    if (editor.isDisposed() || editor.isViewer() || editor.isOneLineMode()) {
                        disposeOverlay(editor);
                        continue;
                    }
                    if (belongsToProject(editor)) {
                        refreshEditor(editor);
                    }
                }
            } finally {
                refreshing = false;
            }
            if (!project.isDisposed()) {
                // Rebuild editor banners after the current diff/notification pass. Running this
                // synchronously from inside a VFS-triggered notification can cause re-entrant
                // document events while the review state is still being applied.
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (!project.isDisposed()) {
                        EditorNotifications.getInstance(project).updateAllNotifications();
                    }
                });
            }
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            task.run();
        } else {
            ApplicationManager.getApplication().invokeLater(task);
        }
    }

    /**
     * Refreshes overlay for the specified editor (EDT only).
     */
    public void refreshEditor(Editor editor) {
        if (editor == null || editor.isDisposed()) {
            return;
        }
        EditorOverlay overlay = overlays.computeIfAbsent(editor, e -> new EditorOverlay());
        overlay.clear(editor);

        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings != null && !settings.isInlineOverlayEnabled()) {
            return;
        }
        ReviewSessionService service = ReviewSessionService.getInstance(project);
        if (service == null) {
            return;
        }
        VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
        if (file == null) {
            return;
        }
        FileReviewState state = service.getStateForFile(file);
        if (state == null || state.getHunks().isEmpty()) {
            return;
        }

        Document doc = editor.getDocument();
        int lineCount = doc.getLineCount();
        if (lineCount <= 0) {
            return;
        }

        TextAttributes addedAttrs = new TextAttributes();
        addedAttrs.setBackgroundColor(HunkInlayRenderer.ADDED_LINE_BG);

        for (DiffHunk hunk : state.getHunks()) {
            int anchorLine = hunk.getAnchorLine(lineCount);
            int anchorOffset = safeLineStartOffset(doc, anchorLine);

            // 1. Block inlay: change summary + deleted lines (visual only)
            InlayProperties props = new InlayProperties()
                    .relatesToPrecedingText(true)
                    .showAbove(true)
                    .priority(0);
            HunkInlayRenderer renderer = new HunkInlayRenderer(hunk, state.getHunks().size());
            Inlay<HunkInlayRenderer> inlay = editor.getInlayModel().addBlockElement(anchorOffset, props, renderer);
            if (inlay != null) {
                overlay.inlays.add(inlay);
            }

            // 1b. One Confirm/Revert pair at the end of the block's last line. For a
            // deletion-only block there is no replacement line, so use its anchor line.
            int actionLine = hunk.getCurrentEndLine() > hunk.getCurrentStartLine()
                    ? Math.min(hunk.getCurrentEndLine() - 1, lineCount - 1)
                    : anchorLine;
            actionLine = Math.max(0, Math.min(actionLine, lineCount - 1));
            int actionOffset = safeLineStartOffset(doc, actionLine);
            LineInlineActionRenderer actionRenderer = new LineInlineActionRenderer(service, file.getPath(), hunk.getIndex());
            Inlay<LineInlineActionRenderer> actionInlay = editor.getInlayModel().addAfterLineEndElement(
                    actionOffset,
                    true,
                    actionRenderer
            );
            if (actionInlay != null) {
                overlay.actionInlays.add(actionInlay);
            }

            // 2. Green highlight for added/modified lines
            if (hunk.getCurrentEndLine() > hunk.getCurrentStartLine()) {
                int startLine = Math.max(0, Math.min(hunk.getCurrentStartLine(), lineCount - 1));
                int endLine = Math.max(startLine + 1, Math.min(hunk.getCurrentEndLine(), lineCount));
                int startOffset = safeLineStartOffset(doc, startLine);
                int endOffset = endLine < lineCount ? safeLineStartOffset(doc, endLine) : doc.getTextLength();
                if (endOffset > startOffset) {
                    RangeHighlighter highlighter = editor.getMarkupModel().addRangeHighlighter(
                            startOffset,
                            endOffset,
                            HighlighterLayer.ADDITIONAL_SYNTAX,
                            addedAttrs,
                            HighlighterTargetArea.LINES_IN_RANGE
                    );
                    highlighter.setErrorStripeMarkColor(HunkInlayRenderer.ADDED_STRIPE);
                    highlighter.setErrorStripeTooltip("Agent added/modified " + hunk.getAddedCount() + " line(s)");
                    overlay.highlighters.add(highlighter);
                }
            }

            // 3. Red error stripe for deleted lines
            if (!hunk.getDeletedLines().isEmpty()) {
                int lineEndOffset = anchorLine < lineCount ? doc.getLineEndOffset(anchorLine) : doc.getTextLength();
                int stripeStart = Math.max(0, anchorOffset);
                int stripeEnd = Math.max(stripeStart, lineEndOffset);
                TextAttributes stripeAttrs = new TextAttributes();
                stripeAttrs.setErrorStripeColor(HunkInlayRenderer.DELETED_STRIPE);
                RangeHighlighter stripe = editor.getMarkupModel().addRangeHighlighter(
                        stripeStart,
                        stripeEnd,
                        HighlighterLayer.ADDITIONAL_SYNTAX + 1,
                        stripeAttrs,
                        HighlighterTargetArea.EXACT_RANGE
                );
                stripe.setErrorStripeMarkColor(HunkInlayRenderer.DELETED_STRIPE);
                stripe.setThinErrorStripeMark(true);
                stripe.setErrorStripeTooltip("Agent deleted " + hunk.getDeletedCount() + " line(s)");
                overlay.highlighters.add(stripe);
            }
        }
    }

    private static int safeLineStartOffset(Document doc, int line) {
        int lineCount = doc.getLineCount();
        if (lineCount <= 0) {
            return 0;
        }
        int clamped = Math.max(0, Math.min(line, lineCount - 1));
        return doc.getLineStartOffset(clamped);
    }

    private void clearHover(Editor editor) {
        EditorOverlay overlay = overlays.get(editor);
        if (overlay == null) {
            return;
        }
        for (Inlay<LineInlineActionRenderer> inlay : overlay.actionInlays) {
            if (inlay.isValid()) {
                LineInlineActionRenderer renderer = inlay.getRenderer();
                boolean was = renderer.isHovered();
                renderer.clearHover();
                if (was) {
                    inlay.repaint();
                }
            }
        }
    }

    private void disposeOverlay(Editor editor) {
        EditorOverlay overlay = overlays.remove(editor);
        if (overlay != null) {
            overlay.clear(editor);
        }
    }

    @Override
    public void dispose() {
        for (Map.Entry<Editor, EditorOverlay> entry : overlays.entrySet()) {
            entry.getValue().clear(entry.getKey());
        }
        overlays.clear();
    }

    private static final class EditorOverlay {
        final List<Inlay<HunkInlayRenderer>> inlays = new ArrayList<>();
        final List<Inlay<LineInlineActionRenderer>> actionInlays = new ArrayList<>();
        final List<RangeHighlighter> highlighters = new ArrayList<>();

        void clear(Editor editor) {
            for (Inlay<HunkInlayRenderer> inlay : inlays) {
                try {
                    if (inlay.isValid()) {
                        inlay.dispose();
                    }
                } catch (Throwable ignored) {
                }
            }
            inlays.clear();
            for (Inlay<LineInlineActionRenderer> inlay : actionInlays) {
                try {
                    if (inlay.isValid()) {
                        inlay.dispose();
                    }
                } catch (Throwable ignored) {
                }
            }
            actionInlays.clear();
            if (editor != null && !editor.isDisposed()) {
                for (RangeHighlighter highlighter : highlighters) {
                    try {
                        editor.getMarkupModel().removeHighlighter(highlighter);
                    } catch (Throwable ignored) {
                    }
                }
            }
            highlighters.clear();
        }
    }
}
