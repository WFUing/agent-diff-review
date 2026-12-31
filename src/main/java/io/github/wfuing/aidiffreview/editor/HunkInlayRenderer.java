package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.ui.JBColor;
import io.github.wfuing.aidiffreview.model.DiffHunk;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.util.Locale;

/**
 * Visual block inlay for a single changed line: a compact "Agent Change +N -M" header and the
 * removed baseline line in red. Confirm / Revert actions live directly after the changed code in
 * {@link LineInlineActionRenderer}; this renderer is intentionally non-interactive.
 */
public final class HunkInlayRenderer implements EditorCustomElementRenderer {
    private static final JBColor ADDED_BG = new JBColor(new Color(0xE6FFEC), new Color(0x23402D));
    private static final JBColor DELETED_BG = new JBColor(new Color(0xFFEBE9), new Color(0x4A2727));
    private static final JBColor BAR_BG = new JBColor(new Color(0xF6F8FA), new Color(0x2B2D30));
    private static final JBColor BAR_BORDER = new JBColor(new Color(0xD0D7DE), new Color(0x43454A));
    private static final JBColor DELETED_TEXT = new JBColor(new Color(0x82071E), new Color(0xF0A3A3));
    private static final JBColor LABEL_TEXT = new JBColor(new Color(0x57606A), new Color(0x9DA7B3));

    public static final JBColor ADDED_LINE_BG = ADDED_BG;
    public static final JBColor DELETED_STRIPE = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    public static final JBColor ADDED_STRIPE = new JBColor(new Color(0x2DA44E), new Color(0x3FB950));

    private final DiffHunk hunk;
    private volatile int lineCount;

    public HunkInlayRenderer(DiffHunk hunk, int lineCount) {
        this.hunk = hunk;
        this.lineCount = lineCount;
    }

    public DiffHunk getHunk() {
        return hunk;
    }

    private int barHeight(Editor editor) {
        return Math.max(22, editor.getLineHeight() + 4);
    }

    private int gapHeight() {
        return hunk.getDeletedLines().isEmpty() ? 0 : 2;
    }

    @Override
    public int calcWidthInPixels(Inlay inlay) {
        Editor editor = inlay.getEditor();
        if (editor == null) {
            return 0;
        }
        int visibleWidth = editor.getScrollingModel().getVisibleArea().width;
        if (visibleWidth <= 0) {
            visibleWidth = editor.getContentComponent().getWidth();
        }
        return Math.max(260, visibleWidth);
    }

    @Override
    public int calcHeightInPixels(Inlay inlay) {
        Editor editor = inlay.getEditor();
        if (editor == null) {
            return 0;
        }
        return barHeight(editor) + gapHeight() + hunk.getDeletedLines().size() * editor.getLineHeight();
    }

    @Override
    public void paint(Inlay inlay, Graphics graphics, Rectangle rect, TextAttributes textAttributes) {
        paintInRect(inlay, graphics, rect);
    }

    @Override
    public void paint(Inlay inlay, Graphics2D graphics, Rectangle2D rect, TextAttributes textAttributes) {
        paintInRect(inlay, graphics, rect.getBounds());
    }

    private void paintInRect(Inlay inlay, Graphics graphics, Rectangle rect) {
        Editor editor = inlay.getEditor();
        if (editor == null || rect == null) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int x = rect.x;
            int y = rect.y;
            int width = Math.max(rect.width, calcWidthInPixels(inlay));
            int lineHeight = editor.getLineHeight();
            int barH = barHeight(editor);
            Font editorFont = editor.getColorsScheme().getFont(EditorFontType.PLAIN);
            Font uiFont = editorFont.deriveFont(Font.BOLD, Math.max(11f, editorFont.getSize() - 1f));

            Rectangle own = new Rectangle(x, y, width, calcHeightInPixels(inlay));
            Rectangle clip = g.getClipBounds();
            g.setClip(clip == null ? own : clip.intersection(own));

            g.setColor(BAR_BG);
            g.fillRect(x, y, width, barH);
            g.setColor(BAR_BORDER);
            g.drawLine(x, y, x + width, y);
            g.drawLine(x, y + barH - 1, x + width, y + barH - 1);

            boolean chinese = "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
            String label;
            if (hunk.getType() == DiffHunk.Type.INSERT) {
                label = (chinese ? "Agent 新增  +" : "Agent Added  +") + hunk.getAddedCount();
            } else if (hunk.getType() == DiffHunk.Type.DELETE) {
                label = (chinese ? "Agent 删除  -" : "Agent Deleted  -") + hunk.getDeletedCount();
            } else {
                label = (chinese ? "Agent 修改  +" : "Agent Modified  +") + hunk.getAddedCount()
                        + "  -" + hunk.getDeletedCount();
            }
            g.setFont(uiFont);
            FontMetrics fm = g.getFontMetrics();
            int labelY = y + (barH - fm.getHeight()) / 2 + fm.getAscent();
            g.setColor(LABEL_TEXT);
            g.drawString(label, x + 10, labelY);
            y += barH;

            if (!hunk.getDeletedLines().isEmpty()) {
                y += gapHeight();
                g.setFont(editorFont);
                FontMetrics lineMetrics = g.getFontMetrics();
                int ascent = lineMetrics.getAscent();
                int descent = lineMetrics.getDescent();
                for (String line : hunk.getDeletedLines()) {
                    g.setColor(DELETED_BG);
                    g.fillRect(x, y, width, lineHeight);
                    int textY = y + (lineHeight - ascent - descent) / 2 + ascent;
                    g.setColor(DELETED_TEXT);
                    g.drawString("- " + expandTabs(line), x + 10, textY);
                    y += lineHeight;
                }
            }
        } finally {
            g.dispose();
        }
    }

    private static String expandTabs(String line) {
        if (line == null) {
            return "";
        }
        String visible = line;
        int end = visible.length();
        if (end > 0 && visible.charAt(end - 1) == '\n') {
            end--;
            if (end > 0 && visible.charAt(end - 1) == '\r') {
                end--;
            }
        } else if (end > 0 && visible.charAt(end - 1) == '\r') {
            end--;
        }
        visible = visible.substring(0, end);
        return visible.indexOf('\t') >= 0 ? visible.replace("\t", "    ") : visible;
    }
}
