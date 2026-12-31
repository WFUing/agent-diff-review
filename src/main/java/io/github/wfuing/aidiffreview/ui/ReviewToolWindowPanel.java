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
import io.github.wfuing.aidiffreview.model.ChangeKind;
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
    private static final JBColor GREEN_SOFT = new JBColor(new Color(0xEAF7EE), new Color(0x1B3A26));
    private static final JBColor NEUTRAL_BTN = new JBColor(new Color(0xF6F8FA), new Color(0x323438));

    private final Project project;

    @SuppressWarnings("FieldCanBeLocal")
    private final ReviewSessionService service;
    private final JBLabel statsLabel = new JBLabel();
    private final JPanel cardsPanel = new JPanel();
    private final JPanel gitNoticePanel = new JPanel(new BorderLayout());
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

        gitNoticePanel.setOpaque(false);
        JPanel north = new JPanel();
        north.setOpaque(false);
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.add(buildHeader(zh));
        north.add(gitNoticePanel);
        add(north, BorderLayout.NORTH);
        add(buildScrollableCards(), BorderLayout.CENTER);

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
                        + (zh ? "个文件" : "file(s)") + " · <b>" + totalHunks + "</b> "
                        + (zh ? "处改动" : "hunk(s)")
                        + " &nbsp; <span style='color:#2DA44E'>+" + totalAdded + "</span>"
                        + " <span style='color:#E5534B'>-" + totalDeleted + "</span></html>");
            } else {
                statsLabel.setText("<html><span style='color:#8B949E'>"
                        + (zh ? "全部已处理" : "all clear") + "</span></html>");
            }
            refreshGitNotice(zh, totalHunks);

            cardsPanel.removeAll();
            if (!hasChanges) {
                cardsPanel.add(Box.createVerticalStrut(26));
                cardsPanel.add(buildEmptyState(zh));
                cardsPanel.add(Box.createVerticalGlue());
            } else if (service != null) {
                for (FileReviewState state : states) {
                    cardsPanel.add(buildFileCard(state, zh));
                    cardsPanel.add(Box.createVerticalStrut(10));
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

    private void refreshGitNotice(boolean zh, int pendingHunks) {
        gitNoticePanel.removeAll();
        ReviewSessionService.GitResolutionNotice notice = service != null ? service.getLastGitResolution() : null;
        if (notice == null || notice.getFiles().isEmpty()) {
            gitNoticePanel.setVisible(false);
            return;
        }
        List<String> files = notice.getFiles();
        int shownCount = Math.min(files.size(), 8);
        String shown = String.join(zh ? "、" : ", ", files.subList(0, shownCount))
                + (files.size() > shownCount ? (zh ? " 等 " + files.size() + " 个" : " … " + files.size() + " total") : "");
        String prefix = pendingHunks == 0
                ? (zh ? "已与 Git 同步，以下文件已提交/合并并自动确认：" : "Synced with Git. Committed/merged and auto-confirmed: ")
                : (zh ? "最近与 Git 同步，以下文件已自动确认：" : "Recently synced with Git and auto-confirmed: ");
        JBLabel label = new JBLabel("<html><b>" + (zh ? "Git 已合并" : "Merged in Git") + "</b> &nbsp; "
                + escapeHtml(prefix + shown) + "</html>");
        label.setFont(label.getFont().deriveFont(12f));
        label.setToolTipText(String.join(zh ? "、" : ", ", files));
        RoundedPanel banner = new RoundedPanel(GREEN_SOFT, GREEN, 10);
        banner.setLayout(new BorderLayout());
        banner.setBorder(JBUI.Borders.empty(7, 10));
        banner.add(label, BorderLayout.CENTER);
        JPanel holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.setBorder(JBUI.Borders.empty(0, 14, 8, 14));
        holder.add(banner, BorderLayout.CENTER);
        gitNoticePanel.add(holder, BorderLayout.CENTER);
        gitNoticePanel.setVisible(true);
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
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

    private JComponent buildFileCard(FileReviewState state, boolean zh) {
        RoundedPanel card = new RoundedPanel(CARD_BG, BORDER, 14);
        card.setLayout(new BorderLayout(0, 9));
        card.setBorder(JBUI.Borders.empty(12, 12, 11, 12));
        card.setAlignmentX(LEFT_ALIGNMENT);

        card.add(buildFileHeader(state, zh), BorderLayout.NORTH);
        card.add(buildFileFooter(state, zh), BorderLayout.SOUTH);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, card.getPreferredSize().height));
        return card;
    }

    private JComponent buildFileHeader(FileReviewState state, boolean zh) {
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.setOpaque(false);
        JBLabel badge = new JBLabel(changeBadge(state.getChangeKind(), zh));
        badge.setFont(badge.getFont().deriveFont(Font.BOLD, 11f));
        badge.setForeground(state.getChangeKind() == ChangeKind.ADDED ? GREEN
                : state.getChangeKind() == ChangeKind.DELETED ? RED : new JBColor(new Color(0x0969DA), new Color(0x58A6FF)));
        badge.setBorder(JBUI.Borders.empty(1, 5));
        badge.setOpaque(true);
        badge.setBackground(state.getChangeKind() == ChangeKind.ADDED
                ? new JBColor(new Color(0xDAFBE1), new Color(0x1B4721))
                : state.getChangeKind() == ChangeKind.DELETED
                ? RED_SOFT
                : new JBColor(new Color(0xDDF4FF), new Color(0x1F3A5F)));

        JBLabel path = new JBLabel(state.getRelativePath());
        path.setFont(path.getFont().deriveFont(Font.BOLD, 13f));
        path.setToolTipText(state.getFilePath());
        left.add(badge);
        left.add(path);

        JBLabel stats = new JBLabel("<html><span style='color:#2DA44E'>+" + state.getTotalAddedLines()
                + "</span> &nbsp;<span style='color:#E5534B'>-" + state.getTotalDeletedLines() + "</span>"
                + " &nbsp;<span style='color:#8B949E'>"
                + (zh ? state.getHunks().size() + " 处" : state.getHunks().size() + " hunk(s)")
                + "</span></html>");
        stats.setFont(stats.getFont().deriveFont(Font.BOLD, 12f));
        header.add(left, BorderLayout.CENTER);
        header.add(stats, BorderLayout.EAST);
        return header;
    }

    private JComponent buildFileFooter(FileReviewState state, boolean zh) {
        JPanel footer = new JPanel(new BorderLayout(6, 0));
        footer.setOpaque(false);

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        left.setOpaque(false);
        RoundButton open = new RoundButton(zh ? "打开文件" : "Open", NEUTRAL_BTN, BORDER, null, false, 4, 9);
        open.addActionListener(e -> openFile(state));
        RoundButton diff = new RoundButton(zh ? "并排对比" : "Diff", NEUTRAL_BTN, BORDER, null, false, 4, 9);
        diff.addActionListener(e -> DiffViewerUtil.openSideBySideDiff(project, state));
        left.add(open);
        left.add(diff);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        right.setOpaque(false);
        RoundButton confirmFile = new RoundButton(zh ? "确认此文件" : "Save File", NEUTRAL_BTN, GREEN, GREEN, false, 4, 9);
        confirmFile.addActionListener(e -> {
            if (service != null) {
                service.acceptFile(state.getFilePath());
            }
        });
        RoundButton cancelFile = new RoundButton(zh ? "取消此文件" : "Cancel File", RED_SOFT, RED, RED, false, 4, 9);
        cancelFile.addActionListener(e -> {
            if (service != null) {
                service.rejectFile(state.getFilePath());
            }
        });
        right.add(confirmFile);
        right.add(cancelFile);

        footer.add(left, BorderLayout.WEST);
        footer.add(right, BorderLayout.EAST);
        return footer;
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

    private static String changeBadge(ChangeKind kind, boolean zh) {
        if (kind == ChangeKind.ADDED) {
            return zh ? "新文件" : "NEW";
        }
        if (kind == ChangeKind.DELETED) {
            return zh ? "已删除" : "DELETED";
        }
        return zh ? "已修改" : "MODIFIED";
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
