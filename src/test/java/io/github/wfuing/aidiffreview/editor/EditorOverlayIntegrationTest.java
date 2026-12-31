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
        decorations = EditorDiffDecorationManager.getInstance(getProject());
        root = LocalFileSystem.getInstance().findFileByPath(getProject().getBasePath());
        assertNotNull(service);
        assertNotNull(decorations);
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

        // Paint the first hunk into a real image. This executes the same drawing code the IDE
        // uses for Accept/Reject buttons and the deleted-lines block.
        Inlay<?> firstInlay = blockInlays.get(0);
        HunkInlayRenderer firstRenderer = (HunkInlayRenderer) firstInlay.getRenderer();
        int height = firstRenderer.calcHeightInPixels(firstInlay);
        assertTrue("inlay must reserve space for the action bar and deleted line", height > 48);
        BufferedImage image = new BufferedImage(900, Math.max(120, height), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            firstRenderer.paint(firstInlay, graphics, new java.awt.geom.Rectangle2D.Double(0, 0, 900, image.getHeight()), new TextAttributes());
        } finally {
            graphics.dispose();
        }
        int paintedPixels = 0;
        Set<Integer> colors = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                if ((argb >>> 24) != 0) {
                    paintedPixels++;
                    colors.add(argb);
                }
            }
        }
        assertTrue("action bar and deleted lines must actually be painted", paintedPixels > 5_000);
        assertTrue("painted UI should contain text, background and button colors", colors.size() > 4);

        // Clicking Accept on the first hunk must remove only that hunk's overlay and leave the
        // working document untouched.
        DiffHunk firstHunk = firstRenderer.getHunk();
        firstRenderer.triggerAccept();
        assertNull("first hunk renderer should be disposed after accepting", service.findHunkAtLine(path, firstHunk.getCurrentStartLine()));
        state = service.getStateForPath(path);
        assertNotNull(state);
        assertEquals("only the second hunk remains pending", 1, state.getHunks().size());
        assertEquals(modified, readText(file));

        List<Inlay<?>> remaining = new ArrayList<>(
                editor.getInlayModel().getBlockElementsInRange(0, editor.getDocument().getTextLength())
        );
        assertEquals("overlay refresh is driven by the service", 1, remaining.size());
        HunkInlayRenderer secondRenderer = (HunkInlayRenderer) remaining.get(0).getRenderer();

        // Clicking Reject on the remaining hunk writes the baseline back through the editor
        // document, and the overlay disappears.
        secondRenderer.triggerReject();
        assertNull("no pending state after both hunks are resolved", service.getStateForPath(path));
        assertTrue("overlay is cleared after reject", editor.getInlayModel().getBlockElementsInRange(
                0, editor.getDocument().getTextLength()).isEmpty());
        assertEquals("only the rejected hunk is reverted in the real file",
                "line-1\nCHANGED-2\nline-3\nline-4\nline-5\n", readText(file));
    }

    private VirtualFile createFile(String name, String content) {
        VirtualFile[] holder = new VirtualFile[1];
        ApplicationManager.getApplication().runWriteAction(() -> {
            try {
                VirtualFile child = root.findChild(name);
                if (child == null) {
                    child = root.createChildData(this, name);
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
