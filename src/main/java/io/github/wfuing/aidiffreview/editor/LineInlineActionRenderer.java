package io.github.wfuing.aidiffreview.editor;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.ui.JBColor;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.util.Locale;

/**
 * Real inline actions anchored at the end of a contiguous changed block. Each block gets one
 * Confirm/Revert pair directly after its last changed line, instead of a far-right button in a
 * block header. Clicking either pill applies to the whole hunk.
 */
public final class LineInlineActionRenderer implements EditorCustomElementRenderer {
    private static final JBColor CONFIRM_BG = new JBColor(new Color(0x1F883D), new Color(0x238636));
    private static final JBColor CONFIRM_HOVER = new JBColor(new Color(0x2DA44E), new Color(0x3FB950));
    private static final JBColor REVERT_BG = new JBColor(new Color(0xFFEBE9), new Color(0x4A2727));
    private static final JBColor REVERT_HOVER = new JBColor(new Color(0xFFD8D4), new Color(0x5A3030));
    private static final JBColor REVERT_BORDER = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final JBColor REVERT_TEXT = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final Color CONFIRM_TEXT = Color.WHITE;
    private static final int LEFT_PAD = 8;
    private static final int RIGHT_PAD = 4;
    private static final int BUTTON_GAP = 5;
    private static final int TEXT_PAD = 9;

    private final ReviewSessionService service;
    private final String filePath;
    private final int hunkIndex;
    private volatile boolean hoverConfirm;
    private volatile boolean hoverRevert;
    private volatile Rectangle confirmLocalRect = new Rectangle();
    private volatile Rectangle revertLocalRect = new Rectangle();

    public LineInlineActionRenderer(ReviewSessionService service, String filePath, int hunkIndex) {
        this.service = service;
        this.filePath = filePath;
        this.hunkIndex = hunkIndex;
    }

    @Override
    public int calcWidthInPixels(Inlay inlay) {
        Editor editor = inlay.getEditor();
        if (editor == null) {
            return 0;
        }
        Font font = actionFont(editor);
        FontMetrics metrics = editor.getContentComponent().getFontMetrics(font);
        boolean chinese = isChinese();
        String confirm = chinese ? "确认" : "Confirm";
        String revert = chinese ? "撤回" : "Revert";
        return LEFT_PAD + metrics.stringWidth(confirm) + TEXT_PAD * 2
                + BUTTON_GAP + metrics.stringWidth(revert) + TEXT_PAD * 2 + RIGHT_PAD;
    }

    @Override
    public int calcHeightInPixels(Inlay inlay) {
        Editor editor = inlay.getEditor();
        return editor == null ? 0 : editor.getLineHeight();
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
        if (editor == null) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Font font = actionFont(editor);
            g.setFont(font);
            FontMetrics metrics = g.getFontMetrics();
            boolean chinese = isChinese();
            String confirm = chinese ? "确认" : "Confirm";
            String revert = chinese ? "撤回" : "Revert";
            int btnH = Math.max(17, Math.min(rect.height - 2, editor.getLineHeight() - 5));
            int btnY = rect.y + Math.max(0, (rect.height - btnH) / 2);
            int confirmW = metrics.stringWidth(confirm) + TEXT_PAD * 2;
            int revertW = metrics.stringWidth(revert) + TEXT_PAD * 2;
            int confirmX = rect.x + LEFT_PAD;
            int revertX = confirmX + confirmW + BUTTON_GAP;
            confirmLocalRect = new Rectangle(confirmX - rect.x, btnY - rect.y, confirmW, btnH);
            revertLocalRect = new Rectangle(revertX - rect.x, btnY - rect.y, revertW, btnH);

            drawPill(g, confirmX, btnY, confirmW, btnH, hoverConfirm ? CONFIRM_HOVER : CONFIRM_BG, CONFIRM_BG);
            drawText(g, confirm, confirmX, btnY, confirmW, btnH, CONFIRM_TEXT, metrics);
            drawPill(g, revertX, btnY, revertW, btnH, hoverRevert ? REVERT_HOVER : REVERT_BG, REVERT_BORDER);
            drawText(g, revert, revertX, btnY, revertW, btnH, REVERT_TEXT, metrics);
        } finally {
            g.dispose();
        }
    }

    private static Font actionFont(Editor editor) {
        Font base = editor.getColorsScheme().getFont(EditorFontType.PLAIN);
        return base.deriveFont(Font.BOLD, Math.max(11f, base.getSize() - 1f));
    }

    private static boolean isChinese() {
        return "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    private static void drawPill(Graphics2D g, int x, int y, int w, int h, Color fill, Color border) {
        g.setColor(fill);
        g.fillRoundRect(x, y, w, h, 10, 10);
        g.setColor(border);
        g.drawRoundRect(x, y, w - 1, h - 1, 10, 10);
    }

    private static void drawText(Graphics2D g, String text, int x, int y, int w, int h, Color color, FontMetrics metrics) {
        g.setColor(color);
        int textX = x + (w - metrics.stringWidth(text)) / 2;
        int textY = y + (h - metrics.getHeight()) / 2 + metrics.getAscent();
        g.drawString(text, textX, textY);
    }

    public boolean isOverConfirm(Inlay<?> inlay, Point point) {
        return contains(inlay, point, confirmLocalRect);
    }

    public boolean isOverRevert(Inlay<?> inlay, Point point) {
        return contains(inlay, point, revertLocalRect);
    }

    private static boolean contains(Inlay<?> inlay, Point point, Rectangle local) {
        Rectangle bounds = inlay.getBounds();
        if (bounds == null || local == null || local.isEmpty()) {
            return false;
        }
        return local.contains(point.x - bounds.x, point.y - bounds.y);
    }

    public boolean updateHover(Inlay<?> inlay, Point point) {
        boolean nextConfirm = isOverConfirm(inlay, point);
        boolean nextRevert = isOverRevert(inlay, point);
        if (nextConfirm != hoverConfirm || nextRevert != hoverRevert) {
            hoverConfirm = nextConfirm;
            hoverRevert = nextRevert;
            return true;
        }
        return false;
    }

    public void clearHover() {
        hoverConfirm = false;
        hoverRevert = false;
    }

    public boolean isHovered() {
        return hoverConfirm || hoverRevert;
    }

    public void triggerConfirm() {
        service.acceptHunk(filePath, hunkIndex);
    }

    public void triggerRevert() {
        service.rejectHunk(filePath, hunkIndex);
    }
}
