package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.ui.JBColor;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;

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
 * Inline block renderer for a single Agent diff hunk.
 *
 * Layout (top to bottom):
 *  - action bar: "Agent Change +N -M" label with clickable confirm-save / cancel buttons
 *  - deleted lines block (red background, "- " prefix) when the hunk removes/replaces lines
 */
public final class HunkInlayRenderer implements EditorCustomElementRenderer {
    private static final JBColor ADDED_BG = new JBColor(new Color(0xE6FFEC), new Color(0x23402D));
    private static final JBColor DELETED_BG = new JBColor(new Color(0xFFEBE9), new Color(0x4A2727));
    private static final JBColor BAR_BG = new JBColor(new Color(0xF6F8FA), new Color(0x2B2D30));
    private static final JBColor BAR_BORDER = new JBColor(new Color(0xD0D7DE), new Color(0x43454A));
    private static final JBColor DELETED_TEXT = new JBColor(new Color(0x82071E), new Color(0xF0A3A3));
    private static final JBColor LABEL_TEXT = new JBColor(new Color(0x57606A), new Color(0x9DA7B3));
    private static final JBColor ACCEPT_BG = new JBColor(new Color(0x2DA44E), new Color(0x2DA44E));
    private static final JBColor ACCEPT_HOVER_BG = new JBColor(new Color(0x2C974B), new Color(0x3FB950));
    private static final JBColor REJECT_BG = new JBColor(new Color(0xF6F8FA), new Color(0x3A3D42));
    private static final JBColor REJECT_HOVER_BG = new JBColor(new Color(0xFFEBE9), new Color(0x5A3030));
    private static final JBColor REJECT_BORDER = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final JBColor REJECT_TEXT = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final Color ACCEPT_TEXT = Color.WHITE;

    public static final JBColor ADDED_LINE_BG = ADDED_BG;
    public static final JBColor DELETED_STRIPE = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    public static final JBColor ADDED_STRIPE = new JBColor(new Color(0x2DA44E), new Color(0x3FB950));

    private final ReviewSessionService service;
    private final String filePath;
    private final DiffHunk hunk;
    private final int totalHunks;

    private volatile boolean hoverAccept;
    private volatile boolean hoverReject;

    /** Hit rectangles relative to inlay origin (rect.x, rect.y). */
    private volatile Rectangle acceptLocalRect = new Rectangle();
    private volatile Rectangle rejectLocalRect = new Rectangle();

    public HunkInlayRenderer(ReviewSessionService service, String filePath, DiffHunk hunk, int totalHunks) {
        this.service = service;
        this.filePath = filePath;
        this.hunk = hunk;
        this.totalHunks = totalHunks;
    }

    public String getFilePath() {
        return filePath;
    }

    public DiffHunk getHunk() {
        return hunk;
    }

    private int barHeight(Editor editor) {
        return Math.max(24, editor.getLineHeight() + 8);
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
        return Math.max(380, editor.getContentComponent().getWidth());
    }

    @Override
    public int calcHeightInPixels(Inlay inlay) {
        Editor editor = inlay.getEditor();
        if (editor == null) {
            return 0;
        }
        int lineHeight = editor.getLineHeight();
        return barHeight(editor) + gapHeight() + hunk.getDeletedLines().size() * lineHeight;
    }

    @Override
    public void paint(Inlay inlay, Graphics graphics, Rectangle rect, TextAttributes textAttributes) {
        paintInRect(inlay, graphics, rect, textAttributes);
    }

    /**
     * Newer IntelliJ platforms invoke the Graphics2D overload. Keep both overrides so the
     * renderer paints identically on every supported platform build.
     */
    @Override
    public void paint(Inlay inlay, Graphics2D graphics, Rectangle2D rect, TextAttributes textAttributes) {
        paintInRect(inlay, graphics, rect.getBounds(), textAttributes);
    }

    private void paintInRect(Inlay inlay, Graphics graphics, Rectangle rect, TextAttributes textAttributes) {
        Editor editor = inlay.getEditor();
        if (editor == null) {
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

            // Clip painting to this inlay area
            Rectangle clip = g.getClipBounds();
            Rectangle own = new Rectangle(x, y, width, calcHeightInPixels(inlay));
            if (clip != null) {
                g.setClip(clip.intersection(own));
            } else {
                g.setClip(own);
            }

            // ---- Action bar ----
            g.setColor(BAR_BG);
            g.fillRect(x, y, width, barH);
            g.setColor(BAR_BORDER);
            g.drawLine(x, y, x + width, y);
            g.drawLine(x, y + barH - 1, x + width, y + barH - 1);

            String label = "Agent Change  +" + hunk.getAddedCount() + "  -" + hunk.getDeletedCount()
                    + (totalHunks > 1 ? "  (" + (hunk.getIndex() + 1) + "/" + totalHunks + ")" : "");
            g.setFont(uiFont);
            FontMetrics labelFm = g.getFontMetrics();
            int labelY = y + (barH - labelFm.getHeight()) / 2 + labelFm.getAscent();
            g.setColor(LABEL_TEXT);
            g.drawString(label, x + 10, labelY);

            int btnH = Math.max(18, barH - 6);
            int btnY = y + (barH - btnH) / 2;
            boolean chinese = "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
            String acceptText = chinese ? "确认保存" : "Confirm & Save";
            String rejectText = chinese ? "取消" : "Cancel";
            int acceptW = Math.max(56, labelFm.stringWidth(acceptText) + 18);
            int rejectW = Math.max(56, labelFm.stringWidth(rejectText) + 18);
            int gap = 6;
            int rightPad = 8;
            int acceptX = x + width - rightPad - acceptW;
            int rejectX = acceptX - gap - rejectW;

            acceptLocalRect = new Rectangle(acceptX - x, btnY - y, acceptW, btnH);
            rejectLocalRect = new Rectangle(rejectX - x, btnY - y, rejectW, btnH);

            // Reject button (outlined)
            drawRoundRect(g, rejectX, btnY, rejectW, btnH, hoverReject ? REJECT_HOVER_BG : REJECT_BG, REJECT_BORDER);
            drawCenteredText(g, rejectText, rejectX, btnY, rejectW, btnH, REJECT_TEXT, uiFont);

            // Accept button (filled)
            drawRoundRect(g, acceptX, btnY, acceptW, btnH, hoverAccept ? ACCEPT_HOVER_BG : ACCEPT_BG, ACCEPT_BG);
            drawCenteredText(g, acceptText, acceptX, btnY, acceptW, btnH, ACCEPT_TEXT, uiFont);

            y += barH;

            // ---- Deleted lines block ----
            if (!hunk.getDeletedLines().isEmpty()) {
                y += gapHeight();
                g.setFont(editorFont);
                FontMetrics fm = g.getFontMetrics();
                int ascent = fm.getAscent();
                int descent = fm.getDescent();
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
        String visible = stripLineTerminator(line);
        return visible.indexOf('\t') >= 0 ? visible.replace("\t", "    ") : visible;
    }

    private static String stripLineTerminator(String line) {
        int end = line.length();
        if (end > 0 && line.charAt(end - 1) == '\n') {
            end--;
            if (end > 0 && line.charAt(end - 1) == '\r') {
                end--;
            }
        } else if (end > 0 && line.charAt(end - 1) == '\r') {
            end--;
        }
        return line.substring(0, end);
    }

    private static void drawRoundRect(Graphics2D g, int x, int y, int w, int h, Color fill, Color border) {
        int arc = 8;
        g.setColor(fill);
        g.fillRoundRect(x, y, w, h, arc, arc);
        g.setColor(border);
        g.drawRoundRect(x, y, w, h, arc, arc);
    }

    private static void drawCenteredText(Graphics2D g, String text, int x, int y, int w, int h, Color color, Font font) {
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int tx = x + (w - fm.stringWidth(text)) / 2;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g.setColor(color);
        g.drawString(text, tx, ty);
    }

    // ------------------------------------------------------------------
    // Hit testing / hover support (called from editor mouse listeners)
    // ------------------------------------------------------------------

    public boolean isOverAccept(Inlay<?> inlay, java.awt.Point point) {
        return containsPoint(inlay, point, acceptLocalRect);
    }

    public boolean isOverReject(Inlay<?> inlay, java.awt.Point point) {
        return containsPoint(inlay, point, rejectLocalRect);
    }

    private static boolean containsPoint(Inlay<?> inlay, java.awt.Point point, Rectangle local) {
        if (local == null || local.isEmpty()) {
            return false;
        }
        Rectangle bounds = inlay.getBounds();
        if (bounds == null) {
            return false;
        }
        int lx = point.x - bounds.x;
        int ly = point.y - bounds.y;
        return local.contains(lx, ly);
    }

    /**
     * Updates hover state; returns true when repaint is required.
     */
    public boolean updateHover(Inlay<?> inlay, java.awt.Point point) {
        boolean newAccept = isOverAccept(inlay, point);
        boolean newReject = isOverReject(inlay, point);
        if (newAccept != hoverAccept || newReject != hoverReject) {
            hoverAccept = newAccept;
            hoverReject = newReject;
            return true;
        }
        return false;
    }

    public void clearHover() {
        hoverAccept = false;
        hoverReject = false;
    }

    public boolean isHovered() {
        return hoverAccept || hoverReject;
    }

    public void triggerAccept() {
        service.acceptHunk(filePath, hunk.getIndex());
    }

    public void triggerReject() {
        service.rejectHunk(filePath, hunk.getIndex());
    }
}
