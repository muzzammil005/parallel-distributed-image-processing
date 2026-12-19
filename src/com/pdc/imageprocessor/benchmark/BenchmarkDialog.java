package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.benchmark.BenchmarkChartPanel.ChartType;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkMode;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkOperation;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkSuiteResult;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.ModeMetrics;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Benchmarking & Visualization dialog for Phase 5.
 * Runs all 5 execution modes across all 4 operations off the Swing EDT,
 * displays a comparison JTable and 3 Java2D charts, and supports CSV/PNG export.
 */
public class BenchmarkDialog extends JDialog {

    private final BufferedImage targetImage;
    private BenchmarkSuiteResult latestSuite;

    private final JButton runAllButton;
    private final JButton exportCsvButton;
    private final JButton saveGraphButton;
    private final JProgressBar progressBar;
    private final JLabel correctnessLabel;
    private final JLabel warningLabel;

    private final DefaultTableModel tableModel;
    private final JTabbedPane chartTabs;
    private final BenchmarkChartPanel timeChart;
    private final BenchmarkChartPanel speedupChart;
    private final BenchmarkChartPanel efficiencyChart;

    public BenchmarkDialog(JFrame owner, BufferedImage targetImage) {
        super(owner, "Phase 5: Performance Benchmarking & Visualization", false);
        this.targetImage = targetImage;

        setMinimumSize(new Dimension(1020, 720));
        setLocationRelativeTo(owner);

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(new EmptyBorder(12, 12, 12, 12));
        setContentPane(root);

        // Top controls + progress bar
        JPanel topPanel = new JPanel(new BorderLayout(8, 6));
        JPanel actionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));

        runAllButton = new JButton("Run All Benchmarks (1 Warm-up + 5 Trials)");
        exportCsvButton = new JButton("Export Benchmark Results (CSV)");
        saveGraphButton = new JButton("Save Graph (PNG)");
        exportCsvButton.setEnabled(false);
        saveGraphButton.setEnabled(false);

        JLabel imageInfoLabel = new JLabel(String.format(
                "Image: %d x %d px", targetImage.getWidth(), targetImage.getHeight()));
        imageInfoLabel.setFont(new Font("SansSerif", Font.BOLD, 12));

        actionBar.add(runAllButton);
        actionBar.add(exportCsvButton);
        actionBar.add(saveGraphButton);
        actionBar.add(imageInfoLabel);

        progressBar = new JProgressBar(0, 20);
        progressBar.setStringPainted(true);
        progressBar.setString("Ready to run benchmarks");

        JPanel statusMessages = new JPanel(new BorderLayout(0, 2));
        correctnessLabel = new JLabel("Correctness Check: Pending");
        correctnessLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        correctnessLabel.setForeground(new Color(40, 80, 130));

        warningLabel = new JLabel("", SwingConstants.RIGHT);
        warningLabel.setForeground(new Color(175, 70, 0));

        statusMessages.add(correctnessLabel, BorderLayout.WEST);
        statusMessages.add(warningLabel, BorderLayout.EAST);

        topPanel.add(actionBar, BorderLayout.NORTH);
        topPanel.add(progressBar, BorderLayout.CENTER);
        topPanel.add(statusMessages, BorderLayout.SOUTH);
        root.add(topPanel, BorderLayout.NORTH);

        // Center: Table (top) + Charts (bottom)
        String[] columns = {
                "Operation",
                "Sequential Time (ms)",
                "Parallel 2 Threads (ms)",
                "Parallel 4 Threads (ms)",
                "Parallel 8 Threads (ms)",
                "Distributed 2 Workers (ms)",
                "Best Performing Mode"
        };
        tableModel = new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable resultsTable = new JTable(tableModel);
        resultsTable.setRowHeight(24);
        resultsTable.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 12));

        JScrollPane tableScroll = new JScrollPane(resultsTable);
        tableScroll.setBorder(BorderFactory.createTitledBorder("Benchmark Results Table (Average of 5 Trials)"));
        tableScroll.setPreferredSize(new Dimension(980, 165));

        timeChart = new BenchmarkChartPanel(ChartType.EXECUTION_TIME);
        speedupChart = new BenchmarkChartPanel(ChartType.SPEEDUP);
        efficiencyChart = new BenchmarkChartPanel(ChartType.EFFICIENCY);

        chartTabs = new JTabbedPane();
        chartTabs.addTab("Execution Time", timeChart);
        chartTabs.addTab("Speedup", speedupChart);
        chartTabs.addTab("Efficiency", efficiencyChart);

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, chartTabs);
        splitPane.setResizeWeight(0.28);
        root.add(splitPane, BorderLayout.CENTER);

        // Wire actions
        runAllButton.addActionListener(e -> handleRunAll());
        exportCsvButton.addActionListener(e -> handleExportCsv());
        saveGraphButton.addActionListener(e -> handleSaveGraph());
    }

    private void handleRunAll() {
        runAllButton.setEnabled(false);
        exportCsvButton.setEnabled(false);
        saveGraphButton.setEnabled(false);
        progressBar.setValue(0);
        progressBar.setString("Starting benchmark suite...");
        warningLabel.setText("");

        SwingWorker<BenchmarkSuiteResult, ProgressUpdate> worker = new SwingWorker<>() {
            @Override
            protected BenchmarkSuiteResult doInBackground() {
                return BenchmarkRunner.runAll(targetImage, (completed, total, message) ->
                        publish(new ProgressUpdate(completed, total, message)));
            }

            @Override
            protected void process(List<ProgressUpdate> chunks) {
                ProgressUpdate latest = chunks.get(chunks.size() - 1);
                progressBar.setMaximum(latest.total);
                progressBar.setValue(latest.completed);
                progressBar.setString(latest.message);
            }

            @Override
            protected void done() {
                runAllButton.setEnabled(true);
                try {
                    latestSuite = get();
                    populateTable(latestSuite);
                    timeChart.setSuiteResult(latestSuite);
                    speedupChart.setSuiteResult(latestSuite);
                    efficiencyChart.setSuiteResult(latestSuite);

                    exportCsvButton.setEnabled(true);
                    saveGraphButton.setEnabled(true);
                    progressBar.setValue(progressBar.getMaximum());
                    progressBar.setString("Benchmark suite complete.");

                    if (latestSuite.totalMismatches == 0) {
                        correctnessLabel.setText("Correctness Check: PASSED (0 pixel mismatches)");
                        correctnessLabel.setForeground(new Color(25, 130, 60));
                    } else {
                        correctnessLabel.setText("Correctness Check: " + latestSuite.totalMismatches + " pixel mismatches!");
                        correctnessLabel.setForeground(new Color(180, 40, 40));
                    }

                    if (latestSuite.distributedWarning != null) {
                        warningLabel.setText(latestSuite.distributedWarning);
                    } else {
                        warningLabel.setText("All 5 modes completed.");
                    }
                } catch (Exception ex) {
                    progressBar.setString("Benchmark failed.");
                    JOptionPane.showMessageDialog(BenchmarkDialog.this,
                            "Benchmark failed: " + ex.getMessage(),
                            "Benchmark Error",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        };

        worker.execute();
    }

    private void populateTable(BenchmarkSuiteResult suite) {
        tableModel.setRowCount(0);
        for (BenchmarkOperation op : BenchmarkOperation.values()) {
            tableModel.addRow(new Object[]{
                    op.getDisplayName(),
                    formatMs(suite.getMetrics(op, BenchmarkMode.SEQUENTIAL)),
                    formatMs(suite.getMetrics(op, BenchmarkMode.PARALLEL_2)),
                    formatMs(suite.getMetrics(op, BenchmarkMode.PARALLEL_4)),
                    formatMs(suite.getMetrics(op, BenchmarkMode.PARALLEL_8)),
                    formatMs(suite.getMetrics(op, BenchmarkMode.DISTRIBUTED_2)),
                    suite.getBestModeName(op)
            });
        }
    }

    private String formatMs(ModeMetrics m) {
        return m.available ? String.format("%.2f", m.avgMs) : "N/A";
    }

    private void handleExportCsv() {
        if (latestSuite == null) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export Benchmark Results (CSV)");
        chooser.setSelectedFile(new File("benchmark_results.csv"));
        chooser.setFileFilter(new FileNameExtensionFilter("CSV Files (*.csv)", "csv"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".csv")) {
            file = new File(file.getParentFile(), file.getName() + ".csv");
        }

        try {
            BenchmarkRunner.exportToCsv(latestSuite, file);
            JOptionPane.showMessageDialog(this,
                    "Exported benchmark results to:\n" + file.getAbsolutePath(),
                    "Export Successful",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to export CSV: " + ex.getMessage(),
                    "Export Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void handleSaveGraph() {
        if (latestSuite == null) {
            return;
        }
        BenchmarkChartPanel activeChart = (BenchmarkChartPanel) chartTabs.getSelectedComponent();
        if (activeChart == null) {
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save Current Graph as PNG");
        chooser.setSelectedFile(new File("benchmark_chart.png"));
        chooser.setFileFilter(new FileNameExtensionFilter("PNG Images (*.png)", "png"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".png")) {
            file = new File(file.getParentFile(), file.getName() + ".png");
        }

        try {
            BufferedImage chartImage = activeChart.renderToImage(1000, 560);
            ImageIO.write(chartImage, "png", file);
            JOptionPane.showMessageDialog(this,
                    "Saved chart to:\n" + file.getAbsolutePath(),
                    "Save Successful",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to save PNG: " + ex.getMessage(),
                    "Save Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private static class ProgressUpdate {
        final int completed;
        final int total;
        final String message;

        ProgressUpdate(int completed, int total, String message) {
            this.completed = completed;
            this.total = total;
            this.message = message;
        }
    }
}
