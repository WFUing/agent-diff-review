package io.github.wfuing.aidiffreview.ui;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import io.github.wfuing.aidiffreview.editor.EditorDiffDecorationManager;
import io.github.wfuing.aidiffreview.model.ChangeKind;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;
import org.jetbrains.annotations.NotNull;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Agent-oriented review workbench shown in the "Agent Diff Review" tool window.
 *
 * <p>The pending changes are rendered with a native, Git-like file tree rather than fixed-height
 * cards. The tool window lists files only (grouped by directory in tree mode, or as a flat list);
 * hunk/line review stays in the main editor. Row height follows the IDE font, and selecting a
 * file enables file-level Confirm / Cancel actions without expanding any line-level details.</p>
 */
public final class ReviewToolWindowPanel extends JPanel implements Disposable {
    private static final JBColor SURFACE_ALT = new JBColor(new Color(0xF3F5F8), new Color(0x1E1F22));
    private static final JBColor LIST_BG = new JBColor(new Color(0xFFFFFF), new Color(0x2B2D30));
    private static final JBColor BORDER = new JBColor(new Color(0xD0D7DE), new Color(0x43454A));
    private static final JBColor MUTED = new JBColor(new Color(0x57606A), new Color(0x9DA7B3));
    private static final JBColor GREEN = new JBColor(new Color(0x1A7F37), new Color(0x3FB950));
    private static final JBColor GREEN_FILL = new JBColor(new Color(0x1F883D), new Color(0x238636));
    private static final JBColor RED = new JBColor(new Color(0xCF222E), new Color(0xF85149));
    private static final JBColor RED_SOFT = new JBColor(new Color(0xFFEBE9), new Color(0x4A2727));
    private static final JBColor BLUE = new JBColor(new Color(0x0969DA), new Color(0x58A6FF));
    private static final JBColor NEUTRAL_BTN = new JBColor(new Color(0xF6F8FA), new Color(0x323438));
    private static final int WIDE_LAYOUT_MIN_WIDTH = 540;
    private static final String CARD_EMPTY = "empty";
    private static final String CARD_TREE = "tree";
    private static final String CARD_DISABLED = "disabled";

    private final Project project;

    @SuppressWarnings("FieldCanBeLocal")
    private final ReviewSessionService service;
    private final JBLabel statsLabel = new JBLabel();
    private final JBCheckBox enabledToggle;
    private final JPanel contentPanel = new JPanel(new CardLayout());
    private final DefaultMutableTreeNode treeRoot = new DefaultMutableTreeNode();
    private final JTree fileTree = new JTree(new DefaultTreeModel(treeRoot));
    private final Map<String, TreePath> filePaths = new HashMap<>();
    private final Set<String> collapsedDirectories = new HashSet<>();
    private final RoundButton confirmAllButton;
    private final RoundButton cancelAllButton;
    private final RoundButton confirmFileButton;
    private final RoundButton cancelFileButton;
    private final RoundButton checkpointButton;
    private final RoundButton syncGitButton;
    private final RoundButton refreshButton;
    private final RoundButton modeButton;
    private final RoundButton collapseButton;
    private final RoundButton expandButton;
    private JPanel disabledPanel;
    private boolean wideLayout;
    private boolean treeMode = true;
    private boolean updatingTree;

    private final Runnable serviceListener = this::reloadFromService;

    public ReviewToolWindowPanel(@NotNull Project project) {
        super(new BorderLayout());
        this.project = project;
        this.service = ReviewSessionService.getInstance(project);

        setBackground(SURFACE_ALT);
        setBorder(BorderFactory.createEmptyBorder());

        boolean zh = isChinese();
        confirmAllButton = new RoundButton(
                zh ? "确认保存全部" : "Save All",
                GREEN_FILL, GREEN_FILL, Color.WHITE, true, 6, 11
        );
        cancelAllButton = new RoundButton(
                zh ? "取消全部" : "Cancel All",
                RED_SOFT, RED, RED, false, 6, 11
        );
        confirmFileButton = new RoundButton(
                zh ? "确认此文件" : "Save File",
                NEUTRAL_BTN, GREEN, GREEN, false, 6, 9
        );
        cancelFileButton = new RoundButton(
                zh ? "取消此文件" : "Cancel File",
                RED_SOFT, RED, RED, false, 6, 9
        );
        checkpointButton = new RoundButton(
                zh ? "设为基线" : "Checkpoint",
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        syncGitButton = new RoundButton(
                zh ? "同步 Git" : "Sync Git",
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        refreshButton = new RoundButton(
                zh ? "刷新" : "Refresh",
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        modeButton = new RoundButton(
                modeButtonLabel(zh),
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        collapseButton = new RoundButton(
                zh ? "折叠" : "Collapse",
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        expandButton = new RoundButton(
                zh ? "展开" : "Expand",
                NEUTRAL_BTN, BORDER, null, false, 5, 9
        );
        enabledToggle = new JBCheckBox(zh ? "启用" : "Enabled", true);
        enabledToggle.setOpaque(false);
        enabledToggle.setFocusable(false);
        enabledToggle.setToolTipText(zh
                ? "工具窗口内的总开关：取消勾选立即暂停插件全部功能，重新勾选即可恢复"
                : "Master switch in the tool window: uncheck to suspend every plugin feature, recheck to resume");

        configureFileTree();
        add(buildHeader(zh), BorderLayout.NORTH);
        add(buildContent(zh), BorderLayout.CENTER);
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
        JPanel wrapper = new JPanel(new BorderLayout(0, 8));
        wrapper.setOpaque(false);
        wrapper.setBorder(JBUI.Borders.empty(10, 12, 7, 12));

        JPanel titleRow = new JPanel(new BorderLayout(8, 0));
        titleRow.setOpaque(false);
        JBLabel title = new JBLabel("Agent Diff Review");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        statsLabel.setFont(statsLabel.getFont().deriveFont(Font.PLAIN, 12f));
        statsLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        titleRow.add(title, BorderLayout.WEST);
        titleRow.add(statsLabel, BorderLayout.CENTER);
        titleRow.add(enabledToggle, BorderLayout.EAST);

        JPanel actions = new JPanel();
        actions.setOpaque(false);
        actions.setLayout(new BoxLayout(actions, BoxLayout.Y_AXIS));

        JPanel primaryRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        primaryRow.setOpaque(false);
        primaryRow.add(confirmFileButton);
        primaryRow.add(cancelFileButton);
        primaryRow.add(confirmAllButton);
        primaryRow.add(cancelAllButton);

        JPanel secondaryRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        secondaryRow.setOpaque(false);
        secondaryRow.add(checkpointButton);
        secondaryRow.add(syncGitButton);
        secondaryRow.add(refreshButton);
        secondaryRow.add(modeButton);
        secondaryRow.add(collapseButton);
        secondaryRow.add(expandButton);

        actions.add(primaryRow);
        actions.add(Box.createVerticalStrut(5));
        actions.add(secondaryRow);

        wrapper.add(titleRow, BorderLayout.NORTH);
        wrapper.add(actions, BorderLayout.CENTER);
        return wrapper;
    }

    private JComponent buildContent(boolean zh) {
        JPanel empty = buildEmptyState(zh);
        disabledPanel = buildDisabledState(zh);

        fileTree.setRootVisible(false);
        fileTree.setShowsRootHandles(true);
        fileTree.setToggleClickCount(1);
        fileTree.setRowHeight(0);
        fileTree.setBackground(LIST_BG);
        fileTree.setCellRenderer(new ReviewTreeCellRenderer());
        fileTree.setBorder(JBUI.Borders.empty(5, 7, 10, 7));
        fileTree.setScrollsOnExpand(true);
        fileTree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        ToolTipManager.sharedInstance().registerComponent(fileTree);

        JBScrollPane scroll = new JBScrollPane(
                fileTree,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        );
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(LIST_BG);
        scroll.getVerticalScrollBar().setUnitIncrement(18);

        contentPanel.setOpaque(false);
        contentPanel.add(empty, CARD_EMPTY);
        contentPanel.add(scroll, CARD_TREE);
        contentPanel.add(disabledPanel, CARD_DISABLED);
        return contentPanel;
    }

    private void configureFileTree() {
        fileTree.addTreeSelectionListener(event -> updateSelectedFileActions());
        fileTree.addTreeExpansionListener(new TreeExpansionListener() {
            @Override
            public void treeExpanded(TreeExpansionEvent event) {
                if (updatingTree) {
                    return;
                }
                DirectoryNode directory = directoryAt(event.getPath());
                if (directory != null) {
                    collapsedDirectories.remove(directory.path);
                }
            }

            @Override
            public void treeCollapsed(TreeExpansionEvent event) {
                if (updatingTree) {
                    return;
                }
                DirectoryNode directory = directoryAt(event.getPath());
                if (directory != null) {
                    collapsedDirectories.add(directory.path);
                }
            }
        });
        fileTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2) {
                    int row = fileTree.getRowForLocation(event.getX(), event.getY());
                    FileReviewState state = fileAtRow(row);
                    if (state != null) {
                        openFile(state);
                    }
                }
            }

            @Override
            public void mousePressed(MouseEvent event) {
                maybeShowFileMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                maybeShowFileMenu(event);
            }
        });
        fileTree.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "agentDiffReview.openSelectedFile");
        fileTree.getActionMap().put("agentDiffReview.openSelectedFile", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                FileReviewState state = selectedFileState();
                if (state != null) {
                    openFile(state);
                }
            }
        });
    }

    private void maybeShowFileMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        int row = fileTree.getRowForLocation(event.getX(), event.getY());
        if (row < 0) {
            return;
        }
        fileTree.setSelectionRow(row);
        FileReviewState state = fileAtRow(row);
        if (state == null) {
            return;
        }
        boolean zh = isChinese();
        JPopupMenu menu = new JPopupMenu();
        JMenuItem open = new JMenuItem(zh ? "打开文件" : "Open File");
        open.addActionListener(e -> openFile(state));
        JMenuItem diff = new JMenuItem(zh ? "并排对比" : "Open Side-by-Side Diff");
        diff.addActionListener(e -> DiffViewerUtil.openSideBySideDiff(project, state));
        JMenuItem confirm = new JMenuItem(zh ? "确认此文件" : "Save File");
        confirm.addActionListener(e -> {
            if (service != null) {
                service.acceptFile(state.getFilePath());
            }
        });
        JMenuItem cancel = new JMenuItem(zh ? "取消此文件" : "Cancel File");
        cancel.addActionListener(e -> {
            if (service != null) {
                service.rejectFile(state.getFilePath());
            }
        });
        menu.add(open);
        menu.add(diff);
        menu.addSeparator();
        menu.add(confirm);
        menu.add(cancel);
        menu.show(fileTree, event.getX(), event.getY());
    }

    private void wireTopActions() {
        confirmFileButton.setToolTipText(isChinese()
                ? "确认保存树中选中的待审文件"
                : "Confirm and save the selected pending file");
        cancelFileButton.setToolTipText(isChinese()
                ? "取消树中选中的待审文件并恢复 baseline"
                : "Cancel the selected pending file and restore its baseline");
        modeButton.setToolTipText(treeMode
                ? (isChinese() ? "切换为平铺文件列表" : "Switch to flat file list")
                : (isChinese() ? "切换为按目录分组的文件树" : "Switch to directory tree"));
        collapseButton.setToolTipText(isChinese()
                ? "折叠所有目录，每个顶层目录收成一行"
                : "Collapse all directories into their top-level rows");
        expandButton.setToolTipText(isChinese()
                ? "展开所有目录，显示全部待审文件"
                : "Expand all directories and show every pending file");

        confirmFileButton.addActionListener(e -> {
            FileReviewState state = selectedFileState();
            if (state != null && service != null) {
                service.acceptFile(state.getFilePath());
            }
        });
        cancelFileButton.addActionListener(e -> {
            FileReviewState state = selectedFileState();
            if (state != null && service != null) {
                service.rejectFile(state.getFilePath());
            }
        });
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
        modeButton.addActionListener(e -> setTreeMode(!treeMode));
        collapseButton.addActionListener(e -> collapseAllDirectories());
        expandButton.addActionListener(e -> expandAllDirectories());
        enabledToggle.addActionListener(e -> setMasterSwitch(enabledToggle.isSelected()));
    }

    private void reloadFromService() {
        Runnable task = () -> {
            if (project.isDisposed()) {
                return;
            }
            List<FileReviewState> states = service != null ? service.getReviewStates() : List.of();
            boolean pluginEnabled = service == null || service.isPluginEnabled();
            enabledToggle.setSelected(pluginEnabled);
            boolean hasChanges = !states.isEmpty();
            confirmAllButton.setEnabled(pluginEnabled && hasChanges);
            cancelAllButton.setEnabled(pluginEnabled && hasChanges);
            collapseButton.setEnabled(pluginEnabled && hasChanges && treeMode);
            expandButton.setEnabled(pluginEnabled && hasChanges && treeMode);
            checkpointButton.setEnabled(pluginEnabled);
            syncGitButton.setEnabled(pluginEnabled);
            refreshButton.setEnabled(pluginEnabled);
            modeButton.setEnabled(pluginEnabled);

            int totalAdded = 0;
            int totalDeleted = 0;
            int totalHunks = 0;
            for (FileReviewState state : states) {
                totalAdded += state.getTotalAddedLines();
                totalDeleted += state.getTotalDeletedLines();
                totalHunks += state.getHunks().size();
            }
            boolean zh = isChinese();
            if (!pluginEnabled) {
                collapsedDirectories.clear();
                statsLabel.setText("<html><span style='color:#8B949E'>"
                        + (zh ? "已关闭" : "disabled") + "</span></html>");
            } else if (hasChanges) {
                statsLabel.setText("<html><b>" + states.size() + "</b> "
                        + (zh ? "个文件" : "file(s)") + " · <b>" + totalHunks + "</b> "
                        + (zh ? "处改动" : "hunk(s)")
                        + " &nbsp; <span style='color:#2DA44E'>+" + totalAdded + "</span>"
                        + " <span style='color:#E5534B'>-" + totalDeleted + "</span></html>");
            } else {
                collapsedDirectories.clear();
                statsLabel.setText("<html><span style='color:#8B949E'>"
                        + (zh ? "全部已处理" : "all clear") + "</span></html>");
            }

            rebuildTreeModel(states);
            String card = !pluginEnabled ? CARD_DISABLED : hasChanges ? CARD_TREE : CARD_EMPTY;
            ((CardLayout) contentPanel.getLayout()).show(contentPanel, card);
            updateSelectedFileActions();
            contentPanel.revalidate();
            contentPanel.repaint();
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            task.run();
        } else {
            ApplicationManager.getApplication().invokeLater(task);
        }
    }

    private void rebuildTreeModel(List<FileReviewState> states) {
        String selectedPath = selectedFilePath();
        fileTree.clearSelection();
        treeRoot.removeAllChildren();
        filePaths.clear();
        if (treeMode) {
            Map<String, DefaultMutableTreeNode> directories = new LinkedHashMap<>();
            for (FileReviewState state : states) {
                String relative = state.getRelativePath().replace('\\', '/');
                while (relative.startsWith("/")) {
                    relative = relative.substring(1);
                }
                String[] parts = relative.split("/");
                if (parts.length == 0 || parts[0].isEmpty()) {
                    continue;
                }
                DefaultMutableTreeNode parent = treeRoot;
                StringBuilder directoryPath = new StringBuilder();
                for (int i = 0; i < parts.length - 1; i++) {
                    if (directoryPath.length() > 0) {
                        directoryPath.append('/');
                    }
                    directoryPath.append(parts[i]);
                    String key = directoryPath.toString();
                    DefaultMutableTreeNode directory = directories.get(key);
                    if (directory == null) {
                        directory = new DefaultMutableTreeNode(new DirectoryNode(parts[i], key));
                        directories.put(key, directory);
                        parent.add(directory);
                    }
                    parent = directory;
                }
                parent.add(new DefaultMutableTreeNode(new FileNode(state), false));
            }
            sortTree(treeRoot);
            compactDirectories(treeRoot);
        } else {
            for (FileReviewState state : states) {
                treeRoot.add(new DefaultMutableTreeNode(new FileNode(state), false));
            }
        }
        ((DefaultTreeModel) fileTree.getModel()).nodeStructureChanged(treeRoot);
        TreePath rootPath = new TreePath(treeRoot);
        updatingTree = true;
        try {
            fileTree.expandPath(rootPath);
            expandDirectories(treeRoot, rootPath);
        } finally {
            updatingTree = false;
        }
        indexFilePaths(treeRoot, rootPath);
        if (selectedPath != null) {
            TreePath restored = filePaths.get(selectedPath);
            if (restored != null) {
                fileTree.setSelectionPath(restored);
                fileTree.scrollPathToVisible(restored);
            }
        }
    }

    /**
     * Mirrors IDEA's compact-directory display: directory chains with a single subdirectory
     * collapse into one row such as {@code src/demo/}, while branching directories keep their
     * normal hierarchy.
     */
    private static void compactDirectories(DefaultMutableTreeNode node) {
        if (node.getUserObject() instanceof DirectoryNode) {
            while (node.getChildCount() == 1) {
                DefaultMutableTreeNode onlyChild = (DefaultMutableTreeNode) node.getChildAt(0);
                if (!(onlyChild.getUserObject() instanceof DirectoryNode)) {
                    break;
                }
                DirectoryNode parent = (DirectoryNode) node.getUserObject();
                DirectoryNode child = (DirectoryNode) onlyChild.getUserObject();
                node.setUserObject(new DirectoryNode(parent.name + "/" + child.name, child.path));
                node.removeAllChildren();
                List<DefaultMutableTreeNode> moved = new ArrayList<>();
                for (int i = 0; i < onlyChild.getChildCount(); i++) {
                    moved.add((DefaultMutableTreeNode) onlyChild.getChildAt(i));
                }
                onlyChild.removeAllChildren();
                for (DefaultMutableTreeNode childNode : moved) {
                    node.add(childNode);
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            compactDirectories((DefaultMutableTreeNode) node.getChildAt(i));
        }
    }

    private void expandDirectories(DefaultMutableTreeNode node, TreePath path) {
        if (node != treeRoot) {
            if (!(node.getUserObject() instanceof DirectoryNode)) {
                return;
            }
            DirectoryNode directory = (DirectoryNode) node.getUserObject();
            if (collapsedDirectories.contains(directory.path)) {
                return;
            }
        }
        fileTree.expandPath(path);
        for (int i = 0; i < node.getChildCount(); i++) {
            DefaultMutableTreeNode child = (DefaultMutableTreeNode) node.getChildAt(i);
            if (child.getUserObject() instanceof DirectoryNode) {
                expandDirectories(child, path.pathByAddingChild(child));
            }
        }
    }

    private static DirectoryNode directoryAt(TreePath path) {
        if (path == null || !(path.getLastPathComponent() instanceof DefaultMutableTreeNode)) {
            return null;
        }
        Object userObject = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
        return userObject instanceof DirectoryNode ? (DirectoryNode) userObject : null;
    }

    private static void sortTree(DefaultMutableTreeNode node) {
        List<DefaultMutableTreeNode> children = new ArrayList<>();
        for (int i = 0; i < node.getChildCount(); i++) {
            children.add((DefaultMutableTreeNode) node.getChildAt(i));
        }
        children.sort(Comparator
                .comparingInt((DefaultMutableTreeNode child) -> child.getUserObject() instanceof DirectoryNode ? 0 : 1)
                .thenComparing(child -> nodeDisplayName(child).toLowerCase(Locale.ROOT)));
        node.removeAllChildren();
        for (DefaultMutableTreeNode child : children) {
            node.add(child);
            sortTree(child);
        }
    }

    private static String nodeDisplayName(DefaultMutableTreeNode node) {
        Object userObject = node.getUserObject();
        if (userObject instanceof DirectoryNode) {
            return ((DirectoryNode) userObject).name;
        }
        if (userObject instanceof FileNode) {
            return baseFileName(((FileNode) userObject).state);
        }
        return String.valueOf(userObject);
    }

    private void indexFilePaths(DefaultMutableTreeNode node, TreePath path) {
        Object userObject = node.getUserObject();
        if (userObject instanceof FileNode) {
            filePaths.put(((FileNode) userObject).state.getFilePath(), path);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            DefaultMutableTreeNode child = (DefaultMutableTreeNode) node.getChildAt(i);
            indexFilePaths(child, path.pathByAddingChild(child));
        }
    }

    private void updateSelectedFileActions() {
        boolean selected = selectedFileState() != null;
        confirmFileButton.setEnabled(selected);
        cancelFileButton.setEnabled(selected);
    }

    private FileReviewState selectedFileState() {
        TreePath selection = fileTree.getSelectionPath();
        if (selection == null) {
            return null;
        }
        Object node = selection.getLastPathComponent();
        if (node instanceof DefaultMutableTreeNode) {
            Object userObject = ((DefaultMutableTreeNode) node).getUserObject();
            if (userObject instanceof FileNode) {
                return ((FileNode) userObject).state;
            }
        }
        return null;
    }

    private String selectedFilePath() {
        FileReviewState state = selectedFileState();
        return state != null ? state.getFilePath() : null;
    }

    private FileReviewState fileAtRow(int row) {
        if (row < 0) {
            return null;
        }
        TreePath path = fileTree.getPathForRow(row);
        if (path == null || !(path.getLastPathComponent() instanceof DefaultMutableTreeNode)) {
            return null;
        }
        Object userObject = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
        return userObject instanceof FileNode ? ((FileNode) userObject).state : null;
    }

    private JPanel buildEmptyState(boolean zh) {
        JPanel empty = new JPanel();
        empty.setOpaque(false);
        empty.setLayout(new BoxLayout(empty, BoxLayout.Y_AXIS));
        empty.setBorder(JBUI.Borders.empty(32, 24));

        JBLabel icon = new JBLabel("✦", SwingConstants.CENTER);
        icon.setFont(icon.getFont().deriveFont(Font.BOLD, 24f));
        icon.setForeground(GREEN);
        icon.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel title = new JBLabel(zh ? "让 Agent 先写，再由你确认" : "Let the agent write. You decide.");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        title.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel body = new JBLabel("<html><div style='text-align:center;width:300px;color:#8B949E'>"
                + (zh
                ? "还没有待确认的改动。<br>运行 Codex、Claude Code 等工具后，文件会自动列在这里；<br>点击文件后，在主编辑器按变更块确认或撤回。"
                : "No pending changes yet.<br>Run Codex, Claude Code, or another agent; changed files appear here automatically.<br>Open a file and confirm or cancel each change block in the main editor.")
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

        empty.add(icon);
        empty.add(Box.createVerticalStrut(6));
        empty.add(title);
        empty.add(Box.createVerticalStrut(8));
        empty.add(body);
        empty.add(Box.createVerticalStrut(14));
        empty.add(buttons);
        return empty;
    }

    private JPanel buildDisabledState(boolean zh) {
        JPanel disabled = new JPanel();
        disabled.setOpaque(false);
        disabled.setLayout(new BoxLayout(disabled, BoxLayout.Y_AXIS));
        disabled.setBorder(JBUI.Borders.empty(32, 24));

        JBLabel icon = new JBLabel("⏸", SwingConstants.CENTER);
        icon.setFont(icon.getFont().deriveFont(Font.BOLD, 24f));
        icon.setForeground(MUTED);
        icon.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel title = new JBLabel(zh ? "Agent Diff Review 已关闭" : "Agent Diff Review is disabled");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        title.setAlignmentX(CENTER_ALIGNMENT);

        JBLabel body = new JBLabel("<html><div style='text-align:center;width:300px;color:#8B949E'>"
                + (zh
                ? "已暂停文件监听、改动记录、编辑器高亮、通知和状态栏提示。<br>重新勾选工具窗口顶部的“启用”，或点击下方按钮即可恢复。"
                : "File watching, change review, editor decorations, notifications and status bar updates are suspended.<br>Recheck Enabled at the top of this tool window, or use the button below to resume.")
                + "</div></html>");
        body.setFont(body.getFont().deriveFont(12f));
        body.setAlignmentX(CENTER_ALIGNMENT);

        RoundButton enable = new RoundButton(
                zh ? "启用插件" : "Enable Plugin",
                GREEN_FILL, GREEN_FILL, Color.WHITE, true, 6, 12
        );
        enable.addActionListener(e -> {
            AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
            if (settings == null) {
                return;
            }
            settings.setPluginEnabled(true);
            if (service != null) {
                service.onPluginEnabledChanged(true);
            }
        });
        enable.setAlignmentX(CENTER_ALIGNMENT);

        disabled.add(icon);
        disabled.add(Box.createVerticalStrut(6));
        disabled.add(title);
        disabled.add(Box.createVerticalStrut(8));
        disabled.add(body);
        disabled.add(Box.createVerticalStrut(14));
        disabled.add(enable);
        return disabled;
    }

    /**
     * Width-driven row detail: compact file names only when narrow; wide rows append status,
     * +/- line totals and hunk count. Tree rows always show the basename under their directory.
     */
    void applyResponsiveLayout(int width) {
        boolean wide = width >= WIDE_LAYOUT_MIN_WIDTH;
        if (wide == wideLayout) {
            return;
        }
        wideLayout = wide;
        fileTree.repaint();
    }

    /** Switches between directory tree (default) and flat file list while preserving selection. */
    void setTreeMode(boolean enabled) {
        if (treeMode == enabled) {
            return;
        }
        treeMode = enabled;
        boolean zh = isChinese();
        modeButton.setText(modeButtonLabel(zh));
        modeButton.setToolTipText(treeMode
                ? (zh ? "切换为平铺文件列表" : "Switch to flat file list")
                : (zh ? "切换为按目录分组的文件树" : "Switch to directory tree"));
        reloadFromService();
    }

    /** Tool-window master switch: same persisted setting as Settings > Tools > Agent Diff Review. */
    private void setMasterSwitch(boolean enabled) {
        AiDiffReviewSettings settings = AiDiffReviewSettings.getInstance(project);
        if (settings == null) {
            return;
        }
        if (settings.isPluginEnabled() == enabled) {
            return;
        }
        settings.setPluginEnabled(enabled);
        if (service != null) {
            service.onPluginEnabledChanged(enabled);
        } else {
            reloadFromService();
        }
    }

    private String modeButtonLabel(boolean zh) {
        return treeMode ? (zh ? "平铺" : "Flat") : (zh ? "树状" : "Tree");
    }

    private void collapseAllDirectories() {
        if (!treeMode) {
            return;
        }
        List<TreePath> directoryPaths = new ArrayList<>();
        for (int row = fileTree.getRowCount() - 1; row >= 0; row--) {
            TreePath path = fileTree.getPathForRow(row);
            DirectoryNode directory = directoryAt(path);
            if (directory != null) {
                collapsedDirectories.add(directory.path);
                directoryPaths.add(path);
            }
        }
        updatingTree = true;
        try {
            for (TreePath path : directoryPaths) {
                fileTree.collapsePath(path);
            }
        } finally {
            updatingTree = false;
        }
        TreePath selection = fileTree.getSelectionPath();
        if (selection != null && fileTree.getRowForPath(selection) < 0) {
            fileTree.clearSelection();
        }
    }

    private void expandAllDirectories() {
        if (!treeMode) {
            return;
        }
        collapsedDirectories.clear();
        updatingTree = true;
        try {
            expandDirectories(treeRoot, new TreePath(treeRoot));
        } finally {
            updatingTree = false;
        }
    }

    JTree getFileTree() {
        return fileTree;
    }

    boolean selectFile(String path) {
        TreePath pathInTree = filePaths.get(path);
        if (pathInTree == null) {
            return false;
        }
        fileTree.setSelectionPath(pathInTree);
        fileTree.scrollPathToVisible(pathInTree);
        return true;
    }

    /** Renders every visible row through the real cell renderer; used by the UI regression tests. */
    List<String> displayedRowTexts() {
        List<String> texts = new ArrayList<>();
        TreeCellRenderer renderer = fileTree.getCellRenderer();
        for (int row = 0; row < fileTree.getRowCount(); row++) {
            TreePath path = fileTree.getPathForRow(row);
            Object value = path.getLastPathComponent();
            Component component = renderer.getTreeCellRendererComponent(
                    fileTree,
                    value,
                    fileTree.isRowSelected(row),
                    fileTree.isExpanded(path),
                    fileTree.getModel().isLeaf(value),
                    row,
                    false
            );
            if (component instanceof SimpleColoredComponent) {
                CharSequence text = ((SimpleColoredComponent) component).getCharSequence(false);
                texts.add(text != null ? text.toString() : "");
            } else {
                texts.add(String.valueOf(component));
            }
        }
        return texts;
    }

    boolean isDisabledStateVisible() {
        return disabledPanel != null && disabledPanel.isVisible();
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

    private static String baseFileName(FileReviewState state) {
        String relativePath = state.getRelativePath();
        int slash = Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\'));
        return slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
    }

    /** Parent directory of a file row, shown after the filename in a muted color when wide. */
    private static String parentDirectory(FileReviewState state) {
        String relativePath = state.getRelativePath().replace('\\', '/');
        while (relativePath.startsWith("/")) {
            relativePath = relativePath.substring(1);
        }
        int slash = relativePath.lastIndexOf('/');
        return slash > 0 ? relativePath.substring(0, slash) + "/" : "";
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

    /** Native IDE tree renderer: one variable-height row per directory or file. */
    private final class ReviewTreeCellRenderer extends ColoredTreeCellRenderer {
        @Override
        public void customizeCellRenderer(
                @NotNull JTree tree,
                Object value,
                boolean selected,
                boolean expanded,
                boolean leaf,
                int row,
                boolean hasFocus
        ) {
            setIcon(null);
            setToolTipText(null);
            Object userObject = value instanceof DefaultMutableTreeNode
                    ? ((DefaultMutableTreeNode) value).getUserObject()
                    : value;
            if (userObject instanceof DirectoryNode) {
                DirectoryNode directory = (DirectoryNode) userObject;
                setIcon(AllIcons.Nodes.Folder);
                append(directory.name + "/", new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, MUTED));
                setToolTipText(directory.path);
                return;
            }
            if (!(userObject instanceof FileNode)) {
                append(String.valueOf(value), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                return;
            }
            FileReviewState state = ((FileNode) userObject).state;
            setIcon(fileIcon(state));
            boolean zh = isChinese();
            SimpleTextAttributes nameAttributes = new SimpleTextAttributes(
                    SimpleTextAttributes.STYLE_BOLD,
                    state.getChangeKind() == ChangeKind.ADDED ? GREEN
                            : state.getChangeKind() == ChangeKind.DELETED ? RED : BLUE
            );
            append(baseFileName(state), nameAttributes);
            if (wideLayout) {
                String parentDirectory = parentDirectory(state);
                if (!parentDirectory.isEmpty()) {
                    append("  " + parentDirectory, SimpleTextAttributes.GRAYED_ATTRIBUTES);
                }
                append("  " + changeBadge(state.getChangeKind(), zh), SimpleTextAttributes.GRAYED_ATTRIBUTES);
                append("  +" + state.getTotalAddedLines(),
                        new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, GREEN));
                append("  -" + state.getTotalDeletedLines(),
                        new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, RED));
                append("  " + (zh ? state.getHunks().size() + " 处" : state.getHunks().size() + " hunk(s)"),
                        SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
            setToolTipText(state.getFilePath());
        }
    }

    private static Icon fileIcon(FileReviewState state) {
        FileType type = FileTypeManager.getInstance().getFileTypeByFileName(baseFileName(state));
        Icon icon = type.getIcon();
        return icon != null ? icon : AllIcons.FileTypes.Any_type;
    }

    private static final class DirectoryNode {
        final String name;
        final String path;

        private DirectoryNode(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    private static final class FileNode {
        final FileReviewState state;

        private FileNode(FileReviewState state) {
            this.state = state;
        }
    }

    /** Small rounded toolbar button with hover state, avoiding native chrome in the header. */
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
