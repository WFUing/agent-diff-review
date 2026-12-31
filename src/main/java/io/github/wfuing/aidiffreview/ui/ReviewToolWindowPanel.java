package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import io.github.wfuing.aidiffreview.editor.EditorDiffDecorationManager;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Agent-oriented review workbench shown in the "Agent Diff Review" tool window.
 *
 * <p>Instead of a plain Git-like file list, pending changes are presented as review cards:
 * a header with progress/summary, primary confirm/cancel actions, and compact per-file cards with
 * file-level Confirm & Save / Cancel actions. Per-hunk actions live only inside the main editor's
 * inline buttons, so the tool window does not duplicate the change list like a Git client.</p>
 */
public final class ReviewToolWindowPanel extends JPanel implements Disposable {
    private static final JBColor SURFACE_ALT = new JBColor(new Color(0xF3F5F8), new Color(0x1E1F22));
    private static final JBColor CARD_BG = new JBColor(new Color(0xFFFFFF), new Color(0x2B2D30));
    private static final JBColor BORDER = new JBColor(new Color(0xD0D7DE), new Color(0x43454A));
    private static final JBColor MUTED = new JBColor(new Color(0x57606A), new Color(0x9DA7B3));
    private static final JBColor GREEN = new JBColor(new Color(0x1A7F37), new Color(0x3FB950));
    private static final JBColor GREEN_FILL = new JBColor(new Color(0x1F883D), new Color(0x238636));
    private static final JBColor RED = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final JBColor RED_SOFT = new JBColor(new Color(0xFFEBE9), new Color(0x4A2727));
    private static final JBColor NEUTRAL_BTN = new JBColor(new Color(0xF6F8FA), new Color(0x323438));
    private static final int WIDE_LAYOUT_MIN_WIDTH = 540;

    private final Project project;

    @SuppressWarnings("FieldCanBeLocal")
    private final ReviewSessionService service;
    private final JBLabel statsLabel = new JBLabel();
    private final JBLabel summaryLabel = new JBLabel();
    private final JPanel cardsPanel = new JPanel();
    private final List<LineRowData> lineRows = new ArrayList<>();
    private boolean wideLayout;
    private final RoundButton confirmAllButton;
    private final RoundButton cancelAllButton;
    private final RoundButton checkpointButton;
    private final RoundButton syncGitButton;
    private final RoundButton refreshButton;

    private final Runnable serviceListener = this::reloadFromService;

    public ReviewToolWindowPanel(@NotNull Project project) {
        super(new BorderLayout());
        this.project = project;
        this.service = ReviewSessionService.getInstance(project);

        setBackground(SURFACE_ALT);
        setBorder(BorderFactory.createEmptyBorder());

        boolean zh = isChinese();
        confirmAllButton = new RoundButton(
                zh ? "确认保存全部" : "Confirm & Save All",
                GREEN_FILL, GREEN_FILL, Color.WHITE, true, 7, 14
        );
        cancelAllButton = new RoundButton(
                zh ? "取消全部" : "Cancel All",
                RED_SOFT, RED, RED, false, 7, 14
        );
        checkpointButton = new RoundButton(
                zh ? "设为基线" : "Set Checkpoint",
                NEUTRAL_BTN, BORDER, null, false, 5, 10
        );
        syncGitButton = new RoundButton(
                zh ? "同步 Git 改动" : "Sync Git Changes",
                NEUTRAL_BTN, BORDER, null, false, 5, 10
        );
        refreshButton = new RoundButton(
                zh ? "刷新" : "Refresh",
                NEUTRAL_BTN, BORDER, null, false, 5, 10
        );

        add(buildHeader(zh), BorderLayout.NORTH);
        add(buildScrollableCards(), BorderLayout.CENTER);
        add(buildSummaryFooter(), BorderLayout.SOUTH);
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                applyResponsiveLayout(getWidth());
            }
        });

        wireTopActions();
        if (service != null) {
            service.addListener(serviceListener);
        }
        reloadFromService();
    }

    private JComponent buildHeader(boolean zh) {
        JPanel wrapper = new JPanel(new BorderLayout(0, 10));
        wrapper.setOpaque(false);
        wrapper.setBorder(JBUI.Borders.empty(14, 14, 8, 14));

        JPanel titleRow = new JPanel(new BorderLayout(10, 0));
        titleRow.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));

        JBLabel title = new JBLabel("Agent Diff Review");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 19f));
        JBLabel subtitle = new JBLabel(zh
                ? "审查 Agent 的代码改动 · 逐项确认保存，或取消后恢复原内容"
                : "Review agent edits · confirm and save each change, or cancel it");
        subtitle.setFont(subtitle.getFont().deriveFont(12f));
        subtitle.setForeground(MUTED);
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(subtitle);

        statsLabel.setFont(statsLabel.getFont().deriveFont(Font.PLAIN, 12f));
        statsLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        titleRow.add(titles, BorderLayout.CENTER);
        titleRow.add(statsLabel, BorderLayout.EAST);

        JPanel actions = new JPanel();
        actions.setOpaque(false);
        actions.setLayout(new BoxLayout(actions, BoxLayout.Y_AXIS));

        JPanel primaryRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        primaryRow.setOpaque(false);
        primaryRow.add(confirmAllButton);
        primaryRow.add(cancelAllButton);

        JPanel secondaryRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        secondaryRow.setOpaque(false);
        secondaryRow.add(checkpointButton);
        secondaryRow.add(syncGitButton);
        secondaryRow.add(refreshButton);

        actions.add(primaryRow);
        actions.add(Box.createVerticalStrut(7));
        actions.add(secondaryRow);

        wrapper.add(titleRow, BorderLayout.NORTH);
        wrapper.add(actions, BorderLayout.CENTER);
        return wrapper;
    }

    private JComponent buildScrollableCards() {
        cardsPanel.setOpaque(false);
        cardsPanel.setLayout(new BoxLayout(cardsPanel, BoxLayout.Y_AXIS));
        cardsPanel.setBorder(JBUI.Borders.empty(4, 14, 18, 14));

        JBScrollPane scroll = new JBScrollPane(
                cardsPanel,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    private JComponent buildSummaryFooter() {
        summaryLabel.setFont(summaryLabel.getFont().deriveFont(Font.BOLD, 12f));
        summaryLabel.setForeground(MUTED);
        summaryLabel.setBorder(JBUI.Borders.empty(8, 16));
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(true);
        footer.setBackground(SURFACE_ALT);
        footer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER));
        footer.add(summaryLabel, BorderLayout.WEST);
        return footer;
    }

    private void wireTopActions() {
        confirmAllButton.addActionListener(e -> {
            if (service != null) {
                service.acceptAll();
            }
        });
        cancelAllButton.addActionListener(e -> {
            if (service != null) {
                service.rejectAll();
            }
        });
        checkpointButton.setToolTipText(isChinese()
                ? "把当前已知文件的磁盘内容设为新的 baseline，之后只看新改动"
                : "Mark known files as the clean baseline for the next agent run");
        checkpointButton.addActionListener(e -> {
            if (service != null) {
                service.captureCheckpoint();
            }
        });
        syncGitButton.setToolTipText(isChinese()
                ? "读取未提交的 Git 改动作为待确认项目（baseline 为 HEAD）"
                : "Load uncommitted Git changes as pending review items (baseline = HEAD)");
        syncGitButton.addActionListener(e -> {
            if (service != null) {
                service.syncFromGit();
            }
        });
        refreshButton.addActionListener(e -> {
            if (service != null) {
                service.flushPendingChanges();
                service.refreshTrackedFiles();
                reloadFromService();
            }
            EditorDiffDecorationManager manager = EditorDiffDecorationManager.getInstance(project);
            if (manager != null) {
                manager.refreshAll();
            }
        });
    }

    private void reloadFromService() {
        Runnable task = () -> {
            if (project.isDisposed()) {
                return;
            }
            List<FileReviewState> states = service != null ? service.getReviewStates() : List.of();
            boolean hasChanges = !states.isEmpty();
            confirmAllButton.setEnabled(hasChanges);
            cancelAllButton.setEnabled(hasChanges);

            int totalAdded = 0;
            int totalDeleted = 0;
            int totalHunks = 0;
            for (FileReviewState state : states) {
                totalAdded += state.getTotalAddedLines();
                totalDeleted += state.getTotalDeletedLines();
                totalHunks += state.getHunks().size();
            }
            boolean zh = isChinese();
            if (hasChanges) {
                statsLabel.setText("<html><b>" + states.size() + "</b> "
                        + (zh ? "个文件 · <b>" + totalHunks + "</b> 行待确认" : "file(s) · <b>" + totalHunks + "</b> line(s) pending")
                        + "</html>");
                summaryLabel.setText("<html>" + (zh ? "合计：" : "Total: ")
                        + "<span style='color:#2DA44E'>+" + totalAdded + "</span> "
                        + "<span style='color:#E5534B'>-" + totalDeleted + "</span>"
                        + (zh ? "（共 " + totalHunks + " 行变动）" : " (" + totalHunks + " changed line(s))")
                        + "</html>");
            } else {
                statsLabel.setText("<html><span style='color:#8B949E'>"
                        + (zh ? "全部已处理" : "all clear") + "</span></html>");
                summaryLabel.setText("");
            }

            cardsPanel.removeAll();
            lineRows.clear();
            boolean wide = getWidth() >= WIDE_LAYOUT_MIN_WIDTH;
            wideLayout = wide;
            if (!hasChanges) {
                cardsPanel.add(Box.createVerticalStrut(26));
                cardsPanel.add(buildEmptyState(zh));
                cardsPanel.add(Box.createVerticalGlue());
            } else if (service != null) {
                for (FileReviewState state : states) {
                    for (DiffHunk hunk : state.getHunks()) {
                        cardsPanel.add(buildLineRow(state, hunk, zh, wide));
                        cardsPanel.add(Box.createVerticalStrut(6));
                    }
                }
            }
            cardsPanel.revalidate();
            cardsPanel.repaint();
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            task.run();
        } else {
            ApplicationManager.getApplication().invokeLater(task);
        }
    }

    private JComponent buildEmptyState(boolean zh) {
        RoundedPanel card = new RoundedPanel(CARD_BG, BORDER, 14);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(JBUI.Borders.empty(26, 24));
        card.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel icon = new JBLabel("✦", SwingConstants.CENTER);
        icon.setFont(icon.getFont().deriveFont(Font.BOLD, 26f));
        icon.setForeground(GREEN);
        icon.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel title = new JBLabel(zh ? "让 Agent 先写，再由你确认" : "Let the agent write. You decide.");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        title.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel body = new JBLabel("<html><div style='text-align:center;width:340px;color:#8B949E'>"
                + (zh
                ? "还没有待确认的改动。<br>运行 Codex、Claude Code 等工具后，改动会自动出现在这里；<br>每一个改动块都可以单独确认保存或取消。"
                : "No pending changes yet.<br>Run Codex, Claude Code, or another agent; edits appear here automatically.<br>Confirm or cancel each hunk separately.")
                + "</div></html>");
        body.setFont(body.getFont().deriveFont(12f));
        body.setAlignmentX(CENTER_ALIGNMENT);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        buttons.setOpaque(false);
        buttons.setAlignmentX(CENTER_ALIGNMENT);
        RoundButton sync = new RoundButton(
                zh ? "扫描 Git 未提交改动" : "Scan Git Changes",
                GREEN_FILL, GREEN_FILL, Color.WHITE, true, 6, 12
        );
        sync.addActionListener(e -> {
            if (service != null) {
                service.syncFromGit();
            }
        });
        RoundButton checkpoint = new RoundButton(
                zh ? "设为当前基线" : "Set Checkpoint",
                NEUTRAL_BTN, BORDER, null, false, 6, 12
        );
        checkpoint.addActionListener(e -> {
            if (service != null) {
                service.captureCheckpoint();
            }
        });
        buttons.add(sync);
        buttons.add(checkpoint);

        card.add(icon);
        card.add(Box.createVerticalStrut(6));
        card.add(title);
        card.add(Box.createVerticalStrut(8));
        card.add(body);
        card.add(Box.createVerticalStrut(14));
        card.add(buttons);
        card.setMaximumSize(new Dimension(430, card.getPreferredSize().height));
        return card;
    }

    private JComponent buildLineRow(FileReviewState state, DiffHunk hunk, boolean zh, boolean wide) {
        RoundedPanel row = new RoundedPanel(CARD_BG, BORDER, 11);
        row.setLayout(new BorderLayout(8, 0));
        row.setBorder(JBUI.Borders.empty(8, 10));
        row.setAlignmentX(LEFT_ALIGNMENT);

        int line = !hunk.getAddedLines().isEmpty()
                ? hunk.getCurrentStartLine() + 1
                : hunk.getBaseStartLine() + 1;
        String detail = lineDetail(hunk, zh);
        String compactHtml = "<html><b>" + escapeHtml(state.getRelativePath()) + "</b></html>";
        String fullHtml = "<html><b>" + escapeHtml(state.getRelativePath()) + " : L" + line + "</b>"
                + " &nbsp;<span style='color:#8B949E'>" + escapeHtml(detail) + "</span></html>";
        JBLabel summary = new JBLabel(wide ? fullHtml : compactHtml);
        summary.setFont(summary.getFont().deriveFont(12f));
        summary.setToolTipText(state.getFilePath() + ":" + line + "  " + detail);
        lineRows.add(new LineRowData(summary, compactHtml, fullHtml));
        row.add(summary, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        buttons.setOpaque(false);
        RoundButton confirm = new RoundButton(
                zh ? "确认" : "Confirm",
                GREEN_FILL, GREEN_FILL, Color.WHITE, true, 3, 11
        );
        confirm.setToolTipText(zh ? "确认保存这一行" : "Confirm and save this line");
        confirm.addActionListener(e -> {
            if (service != null) {
                service.acceptHunk(state.getFilePath(), hunk.getIndex());
            }
        });
        RoundButton revert = new RoundButton(
                zh ? "撤回" : "Revert",
                RED_SOFT, RED, RED, false, 3, 11
        );
        revert.setToolTipText(zh ? "撤回这一行的修改" : "Revert this line change");
        revert.addActionListener(e -> {
            if (service != null) {
                service.rejectHunk(state.getFilePath(), hunk.getIndex());
            }
        });
        buttons.add(confirm);
        buttons.add(revert);
        row.add(buttons, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    void applyResponsiveLayout(int width) {
        boolean wide = width >= WIDE_LAYOUT_MIN_WIDTH;
        if (wide == wideLayout) {
            return;
        }
        wideLayout = wide;
        for (LineRowData row : lineRows) {
            row.label.setText(wide ? row.fullHtml : row.compactHtml);
        }
        cardsPanel.revalidate();
        cardsPanel.repaint();
    }

    private static final class LineRowData {
        final JBLabel label;
        final String compactHtml;
        final String fullHtml;

        private LineRowData(JBLabel label, String compactHtml, String fullHtml) {
            this.label = label;
            this.compactHtml = compactHtml;
            this.fullHtml = fullHtml;
        }
    }

    private static String lineDetail(DiffHunk hunk, boolean zh) {
        String oldLine = hunk.getDeletedLines().isEmpty() ? "" : stripLineEnding(hunk.getDeletedLines().get(0));
        String newLine = hunk.getAddedLines().isEmpty() ? "" : stripLineEnding(hunk.getAddedLines().get(0));
        String text;
        if (!oldLine.isEmpty() && !newLine.isEmpty()) {
            text = (zh ? "修改：" : "changed: ") + oldLine + " → " + newLine;
        } else if (!newLine.isEmpty()) {
            text = (zh ? "新增：" : "added: ") + newLine;
        } else {
            text = (zh ? "删除：" : "removed: ") + oldLine;
        }
        if (text.length() > 110) {
            text = text.substring(0, 109) + "…";
        }
        return text;
    }

    private static String stripLineEnding(String line) {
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

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private void openFile(FileReviewState state) {
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(state.getFilePath());
        if (file == null || !file.isValid()) {
            DiffViewerUtil.openSideBySideDiff(project, state);
            return;
        }
        int line = state.getHunks().isEmpty() ? 0 : Math.max(0, state.getHunks().get(0).getCurrentStartLine());
        OpenFileDescriptor descriptor = new OpenFileDescriptor(project, file, line, 0);
        FileEditorManager.getInstance(project).openTextEditor(descriptor, true);
    }

    private static boolean isChinese() {
        return "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    @Override
    public void dispose() {
        if (service != null) {
            service.removeListener(serviceListener);
        }
    }

    /** Rounded card surface that stays opaque while its children remain transparent. */
    private static final class RoundedPanel extends JPanel {
        private final Color fill;
        private final Color border;
        private final int arc;

        private RoundedPanel(Color fill, Color border, int arc) {
            this.fill = fill;
            this.border = border;
            this.arc = arc;
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(fill);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                g.setColor(border);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            } finally {
                g.dispose();
            }
            super.paintComponent(graphics);
        }
    }

    /** Small modern rounded button with hover state, avoiding native Look&Feel button chrome. */
    private static final class RoundButton extends JButton {
        private final Color fill;
        private final Color border;
        private final Color textColor;
        private boolean hovered;

        private RoundButton(String text, Color fill, Color border, Color textColor, boolean bold, int padY, int padX) {
            super(text);
            this.fill = fill;
            this.border = border;
            this.textColor = textColor;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setFocusable(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(JBUI.Borders.empty(padY, padX));
            setFont(getFont().deriveFont(bold ? Font.BOLD : Font.PLAIN, 12f));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize() {
            Insets insets = getInsets();
            FontMetrics metrics = getFontMetrics(getFont());
            return new Dimension(
                    metrics.stringWidth(getText()) + insets.left + insets.right,
                    metrics.getHeight() + insets.top + insets.bottom
            );
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                Color paintFill = isEnabled() ? fill : new Color(0xE8EAED);
                if (isEnabled() && hovered) {
                    paintFill = blend(paintFill, Color.WHITE, 0.14f);
                }
                g.setColor(paintFill);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                if (border != null) {
                    g.setColor(isEnabled() ? border : new Color(0xC0C4C9));
                    g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
                }
                Color paintText = textColor != null ? textColor : getForeground();
                if (!isEnabled()) {
                    paintText = new Color(0x8C959F);
                }
                g.setFont(getFont());
                g.setColor(paintText);
                FontMetrics metrics = g.getFontMetrics();
                int x = (getWidth() - metrics.stringWidth(getText())) / 2;
                int y = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
                g.drawString(getText(), Math.max(0, x), y);
            } finally {
                g.dispose();
            }
        }

        private static Color blend(Color base, Color over, float amount) {
            int r = Math.round(base.getRed() * (1 - amount) + over.getRed() * amount);
            int g = Math.round(base.getGreen() * (1 - amount) + over.getGreen() * amount);
            int b = Math.round(base.getBlue() * (1 - amount) + over.getBlue() * amount);
            return new Color(clamp(r), clamp(g), clamp(b));
        }

        private static int clamp(int value) {
            return Math.max(0, Math.min(255, value));
        }
    }
}
