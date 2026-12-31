package io.github.wfuing.aidiffreview.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import io.github.wfuing.aidiffreview.editor.EditorDiffDecorationManager;
import io.github.wfuing.aidiffreview.model.ChangeKind;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.service.ReviewSessionService;
import org.jetbrains.annotations.NotNull;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * Tool window panel showing all pending Agent-changed files with stats and batch actions.
 */
public final class ReviewToolWindowPanel extends JPanel implements Disposable {
    private final Project project;
    private final ReviewSessionService service;

    private final JBLabel titleLabel = new JBLabel();
    private final CollectionListModel<FileReviewState> listModel = new CollectionListModel<>();
    private final JBList<FileReviewState> fileList = new JBList<>(listModel);

    private final JButton acceptAllButton = new JButton("Accept All");
    private final JButton rejectAllButton = new JButton("Reject All");
    private final JButton checkpointButton = new JButton("Set Checkpoint");
    private final JButton syncGitButton = new JButton("Sync Git Changes");
    private final JButton refreshButton = new JButton("Refresh");

    private final JButton acceptFileButton = new JButton("Accept File");
    private final JButton rejectFileButton = new JButton("Reject File");
    private final JButton openFileButton = new JButton("Open File");
    private final JButton openDiffButton = new JButton("Side-by-Side Diff");

    private final Runnable serviceListener = this::reloadFromService;

    public ReviewToolWindowPanel(@NotNull Project project) {
        super(new BorderLayout());
        this.project = project;
        this.service = ReviewSessionService.getInstance(project);

        setBorder(JBUI.Borders.empty(8));
        add(buildTopToolbar(), BorderLayout.NORTH);
        add(buildCenterList(), BorderLayout.CENTER);
        add(buildBottomToolbar(), BorderLayout.SOUTH);

        if (service != null) {
            service.addListener(serviceListener);
        }
        reloadFromService();
    }

    private JComponent buildTopToolbar() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));

        titleLabel.setText("Pending Changes");
        titleLabel.setBorder(JBUI.Borders.emptyBottom(6));
        panel.add(titleLabel);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setBorder(JBUI.Borders.emptyBottom(6));
        acceptAllButton.addActionListener(e -> {
            if (service != null) service.acceptAll();
        });
        rejectAllButton.addActionListener(e -> {
            if (service != null) service.rejectAll();
        });
        checkpointButton.setToolTipText("Mark all current files as the clean baseline for the next agent run");
        checkpointButton.addActionListener(e -> {
            if (service != null) service.captureCheckpoint();
        });
        syncGitButton.setToolTipText("Load all uncommitted Git changes as pending review items (baseline = Git HEAD)");
        syncGitButton.addActionListener(e -> {
            if (service != null) service.syncFromGit();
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
        buttons.add(acceptAllButton);
        buttons.add(rejectAllButton);
        buttons.add(checkpointButton);
        buttons.add(syncGitButton);
        buttons.add(refreshButton);
        panel.add(buttons);
        return panel;
    }

    private JComponent buildCenterList() {
        fileList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        fileList.setEmptyText("No pending changes.\nChanges made by Codex / Claude Code appear here once the file is tracked.");
        fileList.setCellRenderer(new FileStateRenderer());
        fileList.addListSelectionListener(e -> updateFileButtons());
        fileList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    openSelectedFile();
                }
            }
        });

        JBScrollPane scrollPane = new JBScrollPane(fileList);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        return scrollPane;
    }

    private JComponent buildBottomToolbar() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        panel.setBorder(JBUI.Borders.emptyTop(6));

        acceptFileButton.addActionListener(e -> {
            FileReviewState state = fileList.getSelectedValue();
            if (service != null && state != null) {
                service.acceptFile(state.getFilePath());
            }
        });
        rejectFileButton.addActionListener(e -> {
            FileReviewState state = fileList.getSelectedValue();
            if (service != null && state != null) {
                service.rejectFile(state.getFilePath());
            }
        });
        openFileButton.addActionListener(e -> openSelectedFile());
        openDiffButton.addActionListener(e -> {
            FileReviewState state = fileList.getSelectedValue();
            if (state != null) {
                DiffViewerUtil.openSideBySideDiff(project, state);
            }
        });

        panel.add(acceptFileButton);
        panel.add(rejectFileButton);
        panel.add(openFileButton);
        panel.add(openDiffButton);
        return panel;
    }

    private void openSelectedFile() {
        FileReviewState state = fileList.getSelectedValue();
        if (state == null) {
            return;
        }
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(state.getFilePath());
        if (file == null || !file.isValid()) {
            return;
        }
        int line = 0;
        List<DiffHunk> hunks = state.getHunks();
        if (!hunks.isEmpty()) {
            line = Math.max(0, hunks.get(0).getCurrentStartLine());
        }
        OpenFileDescriptor descriptor = new OpenFileDescriptor(project, file, line, 0);
        FileEditorManager.getInstance(project).openTextEditor(descriptor, true);
    }

    private void reloadFromService() {
        Runnable task = () -> {
            if (project.isDisposed()) {
                return;
            }
            FileReviewState selected = fileList.getSelectedValue();
            String selectedPath = selected != null ? selected.getFilePath() : null;

            List<FileReviewState> states = service != null ? service.getReviewStates() : List.of();
            listModel.replaceAll(states);

            int totalAdded = 0;
            int totalDeleted = 0;
            for (FileReviewState s : states) {
                totalAdded += s.getTotalAddedLines();
                totalDeleted += s.getTotalDeletedLines();
            }
            if (states.isEmpty()) {
                titleLabel.setText("Pending Changes (none)");
            } else {
                titleLabel.setText("Pending Changes: " + states.size() + " files  (+" + totalAdded + " -" + totalDeleted + ")");
            }

            if (selectedPath != null) {
                for (int i = 0; i < states.size(); i++) {
                    if (states.get(i).getFilePath().equals(selectedPath)) {
                        fileList.setSelectedIndex(i);
                        break;
                    }
                }
            }
            updateFileButtons();
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            task.run();
        } else {
            ApplicationManager.getApplication().invokeLater(task);
        }
    }

    private void updateFileButtons() {
        boolean hasSelection = fileList.getSelectedValue() != null;
        acceptFileButton.setEnabled(hasSelection);
        rejectFileButton.setEnabled(hasSelection);
        FileReviewState selected = fileList.getSelectedValue();
        VirtualFile selectedFile = selected != null
                ? LocalFileSystem.getInstance().findFileByPath(selected.getFilePath())
                : null;
        openFileButton.setEnabled(hasSelection && selectedFile != null && selectedFile.isValid());
        openDiffButton.setEnabled(hasSelection);
        acceptAllButton.setEnabled(!listModel.isEmpty());
        rejectAllButton.setEnabled(!listModel.isEmpty());
    }

    @Override
    public void dispose() {
        if (service != null) {
            service.removeListener(serviceListener);
        }
    }

    private static final class FileStateRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                JList<?> list,
                Object value,
                int index,
                boolean isSelected,
                boolean cellHasFocus
        ) {
            JPanel wrapper = new JPanel(new BorderLayout());
            wrapper.setOpaque(true);
            wrapper.setBackground(isSelected ? list.getSelectionBackground() : list.getBackground());
            wrapper.setBorder(JBUI.Borders.empty(4, 6));

            if (value instanceof FileReviewState) {
                FileReviewState state = (FileReviewState) value;
                SimpleColoredComponent left = new SimpleColoredComponent();
                left.setOpaque(false);
                if (state.getChangeKind() == ChangeKind.ADDED) {
                    left.append("NEW  ", new SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_BOLD,
                            JBColor.GREEN.darker()
                    ));
                } else if (state.getChangeKind() == ChangeKind.DELETED) {
                    left.append("DELETED  ", new SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_BOLD,
                            JBColor.RED
                    ));
                }
                left.append(state.getRelativePath(), SimpleTextAttributes.REGULAR_ATTRIBUTES);

                SimpleColoredComponent right = new SimpleColoredComponent();
                right.setOpaque(false);
                right.append(" +" + state.getTotalAddedLines(),
                        new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, JBColor.GREEN.darker()));
                right.append(" -" + state.getTotalDeletedLines(),
                        new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, JBColor.RED));

                wrapper.add(left, BorderLayout.CENTER);
                wrapper.add(right, BorderLayout.EAST);
            }
            return wrapper;
        }
    }
}
