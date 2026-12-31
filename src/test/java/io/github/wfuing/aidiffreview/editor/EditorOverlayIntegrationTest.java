package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Exercises the real IntelliJ editor integration: document, inlay model, markup model and
 * service callbacks (no mocked UI).
 */
public class EditorOverlayIntegrationTest extends BasePlatformTestCase {
    private ReviewSessionService service;
    private EditorDiffDecorationManager decorations;
    private VirtualFile root;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        service = ReviewSessionService.getInstance(getProject());
        root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
        assertNotNull(service);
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

    public void testEditorShowsInlineDiffPaintsActionsAndAppliesHunkDecisions() throws Exception {
        decorations = EditorDiffDecorationManager.getInstance(getProject());
        assertNotNull(decorations);
        String original = "line-1\nline-2\nline-3\nline-4\nline-5\n";
        String modified = "line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n";
        VirtualFile file = createFile("OverlayDemo.java", original);
        myFixture.openFileInEditor(file);
        Editor editor = myFixture.getEditor();
        String path = file.getPath();
        service.captureBaselineForContent(path, original);

        writeFile(file, modified);
        service.markFileChanged(path);
        service.flushPendingChanges();
        decorations.refreshEditor(editor);

        FileReviewState state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals(2, state.getHunks().size());

        List<Inlay<?>> blockInlays = new ArrayList<>(
                editor.getInlayModel().getBlockElementsInRange(0, editor.getDocument().getTextLength())
        );
        assertEquals("one block inlay per pending hunk", 2, blockInlays.size());
        for (Inlay<?> inlay : blockInlays) {
            assertTrue(inlay.isValid());
            assertTrue("editor must use our renderer", inlay.getRenderer() instanceof HunkInlayRenderer);
        }
        List<Inlay<?>> inlineActionInlays = new ArrayList<>(
                editor.getInlayModel().getAfterLineEndElementsInRange(0, editor.getDocument().getTextLength())
        );
        assertEquals("each changed block gets its own inline Confirm/Revert action", 2, inlineActionInlays.size());
        for (Inlay<?> inlay : inlineActionInlays) {
            assertTrue(inlay.isValid());
            assertTrue("inline actions must be rendered directly after the block's last line",
                    inlay.getRenderer() instanceof LineInlineActionRenderer);
        }

        List<RangeHighlighter> addedLineHighlighters = new ArrayList<>();
        List<RangeHighlighter> deletedLineStripes = new ArrayList<>();
        for (RangeHighlighter highlighter : editor.getMarkupModel().getAllHighlighters()) {
            TextAttributes attributes = highlighter.getTextAttributes(null);
            if (attributes != null && HunkInlayRenderer.ADDED_LINE_BG.equals(attributes.getBackgroundColor())) {
                addedLineHighlighters.add(highlighter);
            }
            if (HunkInlayRenderer.DELETED_STRIPE.equals(highlighter.getErrorStripeMarkColor(null))) {
                deletedLineStripes.add(highlighter);
            }
        }
        assertEquals("each modified line gets a green line highlight", 2, addedLineHighlighters.size());
        assertEquals("each removed line gets a red deletion stripe", 2, deletedLineStripes.size());
        for (RangeHighlighter highlighter : addedLineHighlighters) {
            assertTrue(highlighter.isValid());
            assertTrue(highlighter.getStartOffset() < highlighter.getEndOffset());
        }

        // Paint the visual deleted-line block and the real after-line-end inline action pills.
        Inlay<?> firstInlay = blockInlays.get(0);
        HunkInlayRenderer firstRenderer = (HunkInlayRenderer) firstInlay.getRenderer();
        int height = firstRenderer.calcHeightInPixels(firstInlay);
        assertTrue("visual inlay must reserve space for the summary and deleted line", height > 32);
        BufferedImage blockImage = new BufferedImage(900, Math.max(120, height), BufferedImage.TYPE_INT_ARGB);
        Graphics2D blockGraphics = blockImage.createGraphics();
        try {
            firstRenderer.paint(firstInlay, blockGraphics, new java.awt.geom.Rectangle2D.Double(0, 0, 900, blockImage.getHeight()), new TextAttributes());
        } finally {
            blockGraphics.dispose();
        }
        int paintedPixels = 0;
        Set<Integer> colors = new HashSet<>();
        for (int y = 0; y < blockImage.getHeight(); y++) {
            for (int x = 0; x < blockImage.getWidth(); x++) {
                int argb = blockImage.getRGB(x, y);
                if ((argb >>> 24) != 0) {
                    paintedPixels++;
                    colors.add(argb);
                }
            }
        }
        assertTrue("deleted line block must actually be painted", paintedPixels > 2_000);
        assertTrue("painted diff should contain text and background colors", colors.size() > 3);

        Inlay<?> firstActionInlay = inlineActionInlays.get(0);
        LineInlineActionRenderer firstActionRenderer = (LineInlineActionRenderer) firstActionInlay.getRenderer();
        int actionWidth = Math.max(120, firstActionRenderer.calcWidthInPixels(firstActionInlay) + 8);
        int actionHeight = Math.max(24, firstActionRenderer.calcHeightInPixels(firstActionInlay) + 4);
        BufferedImage actionImage = new BufferedImage(actionWidth, actionHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D actionGraphics = actionImage.createGraphics();
        try {
            firstActionRenderer.paint(firstActionInlay, actionGraphics,
                    new java.awt.geom.Rectangle2D.Double(0, 0, actionWidth, actionHeight), new TextAttributes());
        } finally {
            actionGraphics.dispose();
        }
        int actionPainted = 0;
        Set<Integer> actionColors = new HashSet<>();
        for (int y = 0; y < actionImage.getHeight(); y++) {
            for (int x = 0; x < actionImage.getWidth(); x++) {
                int argb = actionImage.getRGB(x, y);
                if ((argb >>> 24) != 0) {
                    actionPainted++;
                    actionColors.add(argb);
                }
            }
        }
        assertTrue("inline Confirm/Revert pills must actually be painted", actionPainted > 300);
        assertTrue("inline actions should contain button and text colors", actionColors.size() > 4);

        // Clicking Accept on the first hunk must remove only that hunk's overlay and leave the
        // working document untouched.
        DiffHunk firstHunk = firstRenderer.getHunk();
        firstActionRenderer.triggerConfirm();
        assertNull("first hunk renderer should be disposed after accepting", service.findHunkAtLine(path, firstHunk.getCurrentStartLine()));
        state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals("only the second hunk remains pending", 1, state.getHunks().size());
        assertEquals(modified, readText(file));

        List<Inlay<?>> remainingActions = new ArrayList<>(
                editor.getInlayModel().getAfterLineEndElementsInRange(0, editor.getDocument().getTextLength())
        );
        assertEquals("overlay refresh is driven by the service", 1, remainingActions.size());
        LineInlineActionRenderer secondActionRenderer = (LineInlineActionRenderer) remainingActions.get(0).getRenderer();

        // Clicking Reject on the remaining hunk writes the baseline back through the editor
        // document, and the overlay disappears.
        secondActionRenderer.triggerRevert();
        assertNull("no pending state after both hunks are resolved", service.getStateForPath(path));
        assertTrue("overlay is cleared after reject", editor.getInlayModel().getBlockElementsInRange(
                0, editor.getDocument().getTextLength()).isEmpty());
        assertTrue("inline actions are cleared after reject", editor.getInlayModel().getAfterLineEndElementsInRange(
                0, editor.getDocument().getTextLength()).isEmpty());
        assertEquals("only the rejected hunk is reverted in the real file",
                "line-1\nCHANGED-2\nline-3\nline-4\nline-5\n", readText(file));
    }

    /**
     * Regression for the real IDE startup path: the decoration manager is a lazy project
     * service, so merely registering endpoints in plugin.xml does not create it. Startup must
     * instantiate it and existing editors must receive inline block actions without Refresh.
     */
    public void testStartupAutomaticallyDecoratesEditorWithoutManualRefresh() throws Exception {
        String original = "line-1\nline-2\nline-3\n";
        String modified = "line-1\nCHANGED-2\nline-3\n";
        VirtualFile file = createFile("StartupOverlayDemo.java", original);
        myFixture.openFileInEditor(file);
        Editor editor = myFixture.getEditor();
        String path = file.getPath();
        service.captureBaselineForContent(path, original);

        writeFile(file, modified);
        service.markFileChanged(path);
        service.flushPendingChanges();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        List<Inlay<?>> actions = new ArrayList<>(
                editor.getInlayModel().getAfterLineEndElementsInRange(
                        0, editor.getDocument().getTextLength()));
        assertEquals("startup must decorate the already-open changed block automatically", 1, actions.size());
        assertTrue(actions.get(0).getRenderer() instanceof LineInlineActionRenderer);
        assertEquals("startup decoration must not modify the editor document", modified, editor.getDocument().getText());
    }

    public void testMultiLineBlockGetsSingleActionAfterItsLastLine() throws Exception {
        decorations = EditorDiffDecorationManager.getInstance(getProject());
        String original = "line-1\nline-2\nline-3\nline-4\nline-5\n";
        String modified = "line-1\nCHANGED-2\nCHANGED-3\nline-4\nline-5\n";
        VirtualFile file = createFile("BlockEndActionDemo.java", original);
        myFixture.openFileInEditor(file);
        Editor editor = myFixture.getEditor();
        String path = file.getPath();
        service.captureBaselineForContent(path, original);
        // Simulate the real external-agent path: the file is written on disk, then the review
        // session is flushed synchronously instead of waiting for its debounce alarm.
        writeFile(file, modified);
        service.markFileChanged(path);
        service.flushPendingChanges();
        decorations.refreshEditor(editor);

        FileReviewState state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals("adjacent changed lines must stay one contiguous block", 1, state.getHunks().size());
        DiffHunk block = state.getHunks().get(0);
        assertEquals(block.toString(), DiffHunk.Type.REPLACE, block.getType());
        assertEquals(2, state.getHunks().get(0).getAddedCount());
        assertEquals(2, state.getHunks().get(0).getDeletedCount());

        List<Inlay<?>> actions = new ArrayList<>(
                editor.getInlayModel().getAfterLineEndElementsInRange(
                        0, editor.getDocument().getTextLength()));
        assertEquals("the whole block must expose exactly one action pair", 1, actions.size());
        assertEquals("buttons must sit after the last changed line (zero-based line 2)",
                2, editor.getDocument().getLineNumber(actions.get(0).getOffset()));
        assertTrue(actions.get(0).getRenderer() instanceof LineInlineActionRenderer);
    }

    private VirtualFile createFile(String name, String content) {
        // The test project directory (and the plugin's persisted baselines) can be reused
        // between runs. A unique name keeps each test's baseline isolated from earlier runs.
        String uniqueName = name.endsWith(".java")
                ? name.substring(0, name.length() - ".java".length()) + "-" + UUID.randomUUID() + ".java"
                : name + "-" + UUID.randomUUID();
        String finalName = uniqueName;
        VirtualFile[] holder = new VirtualFile[1];
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VirtualFile child = root.findChild(finalName);
                if (child == null) {
                    child = root.createChildData(this, finalName);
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

    private static void writeFile(VirtualFile file, String content) {
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VfsUtil.saveText(file, content);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static String readText(VirtualFile file) throws Exception {
        return Files.readString(Path.of(file.getPath()), StandardCharsets.UTF_8);
    }
}
