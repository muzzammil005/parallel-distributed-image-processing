package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.benchmark.BenchmarkChartPanel.ChartType;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkMode;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkOperation;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkSuiteResult;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.ModeMetrics;
import com.pdc.imageprocessor.benchmark.BenchmarkRunner.ScalabilityEntry;
import com.pdc.imageprocessor.distributed.MasterClient;
import com.pdc.imageprocessor.distributed.MasterClient.DistributedResult;
import com.pdc.imageprocessor.distributed.MasterClient.LoadBalanceMode;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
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
    private final DefaultTableModel validationTableModel;
    private final DefaultTableModel loadBalanceTableModel;
    private final JButton compareLoadBalanceButton;
    private final JLabel loadBalanceStatusLabel;
    private final DefaultTableModel scalabilityTableModel;
    private final JComboBox<BenchmarkOperation> scalabilityOpSelector;
    private final JButton runScalabilityButton;
    private final JButton exportScalabilityCsvButton;
    private final JLabel scalabilityStatusLabel;
    private List<ScalabilityEntry> latestScalabilityEntries;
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

        String[] validationColumns = {
                "Operation",
                "Comparison",
                "MSE",
                "Max Channel Diff",
                "Matching Pixels (%)",
                "Mismatches",
                "Status"
        };
        validationTableModel = new DefaultTableModel(validationColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable validationTable = new JTable(validationTableModel);
        validationTable.setRowHeight(22);
        validationTable.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 12));
        JScrollPane validationScroll = new JScrollPane(validationTable);

        // Phase 6C: Static vs Dynamic Load Balancing comparison tab
        JPanel loadBalancePanel = new JPanel(new BorderLayout(6, 6));
        JPanel lbHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        compareLoadBalanceButton = new JButton("Compare Static vs Dynamic (2 Workers)");
        loadBalanceStatusLabel = new JLabel("Requires Worker 1 (5001) & Worker 2 (5002) online.");
        lbHeader.add(compareLoadBalanceButton);
        lbHeader.add(loadBalanceStatusLabel);

        String[] lbColumns = {
                "Operation",
                "Static Time (ms)",
                "Static Split (W1/W2)",
                "Dynamic Time (ms)",
                "Dynamic Split (W1/W2)",
                "Dyn W1 (ms)",
                "Dyn W2 (ms)",
                "Validation"
        };
        loadBalanceTableModel = new DefaultTableModel(lbColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable lbTable = new JTable(loadBalanceTableModel);
        lbTable.setRowHeight(22);
        lbTable.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 12));
        loadBalancePanel.add(lbHeader, BorderLayout.NORTH);
        loadBalancePanel.add(new JScrollPane(lbTable), BorderLayout.CENTER);

        // Phase 6D: Multi-Size Scalability Suite tab (500, 1500, 3000, 5000)
        JPanel scalabilityPanel = new JPanel(new BorderLayout(6, 6));
        JPanel scalHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scalabilityOpSelector = new JComboBox<>(BenchmarkOperation.values());
        scalabilityOpSelector.setSelectedItem(BenchmarkOperation.SOBEL_EDGE);
        runScalabilityButton = new JButton("Run Scalability Suite (500-5000px)");
        exportScalabilityCsvButton = new JButton("Export Scalability CSV");
        exportScalabilityCsvButton.setEnabled(false);
        scalabilityStatusLabel = new JLabel("1 warm-up + " + BenchmarkRunner.DEFAULT_TRIALS + " trials per size.");

        scalHeader.add(new JLabel("Operation:"));
        scalHeader.add(scalabilityOpSelector);
        scalHeader.add(runScalabilityButton);
        scalHeader.add(exportScalabilityCsvButton);
        scalHeader.add(scalabilityStatusLabel);

        String[] scalColumns = {
                "Size",
                "Operation",
                "Mode",
                "Avg Time (ms)",
                "Speedup",
                "Efficiency",
                "Validation",
                "Status"
        };
        scalabilityTableModel = new DefaultTableModel(scalColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable scalTable = new JTable(scalabilityTableModel);
        scalTable.setRowHeight(22);
        scalTable.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 12));
        scalabilityPanel.add(scalHeader, BorderLayout.NORTH);
        scalabilityPanel.add(new JScrollPane(scalTable), BorderLayout.CENTER);

        chartTabs = new JTabbedPane();
        chartTabs.addTab("Execution Time", timeChart);
        chartTabs.addTab("Speedup", speedupChart);
        chartTabs.addTab("Efficiency", efficiencyChart);
        chartTabs.addTab("Correctness Validation", validationScroll);
        chartTabs.addTab("Static vs. Dynamic", loadBalancePanel);
        chartTabs.addTab("Scalability Suite", scalabilityPanel);

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, chartTabs);
        splitPane.setResizeWeight(0.28);
        root.add(splitPane, BorderLayout.CENTER);

        // Wire actions
        runAllButton.addActionListener(e -> handleRunAll());
        exportCsvButton.addActionListener(e -> handleExportCsv());
        saveGraphButton.addActionListener(e -> handleSaveGraph());
        compareLoadBalanceButton.addActionListener(e -> handleCompareLoadBalance());
        runScalabilityButton.addActionListener(e -> handleRunScalability());
        exportScalabilityCsvButton.addActionListener(e -> handleExportScalabilityCsv());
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
                    populateValidationTable(latestSuite);
                    timeChart.setSuiteResult(latestSuite);
                    speedupChart.setSuiteResult(latestSuite);
                    efficiencyChart.setSuiteResult(latestSuite);

                    exportCsvButton.setEnabled(true);
                    saveGraphButton.setEnabled(true);
                    progressBar.setValue(progressBar.getMaximum());
                    progressBar.setString("Benchmark suite complete.");

                    if (latestSuite.totalMismatches == 0) {
                        correctnessLabel.setText("Correctness Validation: PASS (0 mismatches, Max Diff: 0, MSE: 0.0000)");
                        correctnessLabel.setForeground(new Color(25, 130, 60));
                    } else {
                        correctnessLabel.setText("Correctness Validation: MISMATCH (" + latestSuite.totalMismatches + " pixel mismatches)");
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

    private void handleCompareLoadBalance() {
        compareLoadBalanceButton.setEnabled(false);
        loadBalanceStatusLabel.setText("Running Static vs Dynamic comparison...");
        loadBalanceTableModel.setRowCount(0);

        SwingWorker<Void, Object[]> worker = new SwingWorker<>() {
            @Override
            protected Void doInBackground() throws Exception {
                for (BenchmarkOperation op : BenchmarkOperation.values()) {
                    DistributedResult staticRes = MasterClient.processDistributed(
                            targetImage, op.getProtocolOp(), op.getBrightnessDelta(), LoadBalanceMode.STATIC);
                    DistributedResult dynamicRes = MasterClient.processDistributed(
                            targetImage, op.getProtocolOp(), op.getBrightnessDelta(), LoadBalanceMode.DYNAMIC);

                    ImageValidator.ValidationResult val = ImageValidator.compare(staticRes.image, dynamicRes.image);
                    publish(new Object[]{
                            op.getDisplayName(),
                            String.format("%.2f", staticRes.elapsedMs),
                            staticRes.worker1Rows + " / " + staticRes.worker2Rows,
                            String.format("%.2f", dynamicRes.elapsedMs),
                            dynamicRes.worker1Rows + " / " + dynamicRes.worker2Rows,
                            String.format("%.2f", dynamicRes.worker1TimeMs),
                            String.format("%.2f", dynamicRes.worker2TimeMs),
                            val.status
                    });
                }
                return null;
            }

            @Override
            protected void process(List<Object[]> chunks) {
                for (Object[] row : chunks) {
                    loadBalanceTableModel.addRow(row);
                }
            }

            @Override
            protected void done() {
                compareLoadBalanceButton.setEnabled(true);
                try {
                    get();
                    loadBalanceStatusLabel.setText("Static vs Dynamic comparison complete.");
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    loadBalanceStatusLabel.setText("Failed: " + cause.getMessage());
                }
            }
        };

        worker.execute();
    }

    private void handleRunScalability() {
        BenchmarkOperation op = (BenchmarkOperation) scalabilityOpSelector.getSelectedItem();
        if (op == null) {
            return;
        }

        runScalabilityButton.setEnabled(false);
        exportScalabilityCsvButton.setEnabled(false);
        scalabilityTableModel.setRowCount(0);
        scalabilityStatusLabel.setText("Running multi-size scalability suite...");

        SwingWorker<List<ScalabilityEntry>, ProgressUpdate> worker = new SwingWorker<>() {
            @Override
            protected List<ScalabilityEntry> doInBackground() {
                return BenchmarkRunner.runScalabilitySuite(
                        op,
                        BenchmarkRunner.SCALABILITY_SIZES,
                        BenchmarkRunner.DEFAULT_TRIALS,
                        MasterClient.DEFAULT_HOST, MasterClient.WORKER_1_PORT,
                        MasterClient.DEFAULT_HOST, MasterClient.WORKER_2_PORT,
                        (completed, total, message) -> publish(new ProgressUpdate(completed, total, message)));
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
                runScalabilityButton.setEnabled(true);
                try {
                    latestScalabilityEntries = get();
                    for (ScalabilityEntry e : latestScalabilityEntries) {
                        scalabilityTableModel.addRow(new Object[]{
                                e.width + "x" + e.height,
                                e.operation.getDisplayName(),
                                e.mode.getDisplayName(),
                                e.available ? String.format("%.2f", e.avgMs) : "N/A",
                                (e.available && e.speedup > 0) ? String.format("%.2fx", e.speedup) : "N/A",
                                (e.available && e.efficiencyPct > 0) ? String.format("%.1f%%", e.efficiencyPct) : "N/A",
                                e.validationStatus,
                                e.statusReason
                        });
                    }
                    exportScalabilityCsvButton.setEnabled(true);
                    scalabilityStatusLabel.setText("Scalability suite complete (" + latestScalabilityEntries.size() + " rows).");
                    progressBar.setValue(progressBar.getMaximum());
                    progressBar.setString("Scalability suite complete.");
                } catch (Exception ex) {
                    scalabilityStatusLabel.setText("Scalability suite failed: " + ex.getMessage());
                }
            }
        };

        worker.execute();
    }

    private void handleExportScalabilityCsv() {
        if (latestScalabilityEntries == null || latestScalabilityEntries.isEmpty()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export Scalability Results (CSV)");
        chooser.setSelectedFile(new File("scalability_results.csv"));
        chooser.setFileFilter(new FileNameExtensionFilter("CSV Files (*.csv)", "csv"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".csv")) {
            file = new File(file.getParentFile(), file.getName() + ".csv");
        }

        try {
            BenchmarkRunner.exportScalabilityToCsv(latestScalabilityEntries, file);
            JOptionPane.showMessageDialog(this,
                    "Exported scalability results to:\n" + file.getAbsolutePath(),
                    "Export Successful",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to export scalability CSV: " + ex.getMessage(),
                    "Export Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void populateValidationTable(BenchmarkSuiteResult suite) {
        validationTableModel.setRowCount(0);
        BenchmarkMode[] comparedModes = {
                BenchmarkMode.PARALLEL_2,
                BenchmarkMode.PARALLEL_4,
                BenchmarkMode.PARALLEL_8,
                BenchmarkMode.DISTRIBUTED_2
        };

        for (BenchmarkOperation op : BenchmarkOperation.values()) {
            for (BenchmarkMode mode : comparedModes) {
                ModeMetrics m = suite.getMetrics(op, mode);
                String comparison = "Sequential vs " + mode.getDisplayName();
                if (m.available) {
                    validationTableModel.addRow(new Object[]{
                            op.getDisplayName(),
                            comparison,
                            String.format("%.6f", m.mse),
                            m.maxChannelDiff,
                            String.format("%.2f%%", m.matchingPixelPct),
                            m.mismatchCount,
                            m.validationStatus
                    });
                } else {
                    validationTableModel.addRow(new Object[]{
                            op.getDisplayName(),
                            comparison,
                            "N/A",
                            "N/A",
                            "N/A",
                            "N/A",
                            "N/A"
                    });
                }
            }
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
        if (!(chartTabs.getSelectedComponent() instanceof BenchmarkChartPanel activeChart)) {
            JOptionPane.showMessageDialog(this,
                    "Please select a chart tab (Execution Time, Speedup, or Efficiency) to save as PNG.",
                    "Select a Chart Tab",
                    JOptionPane.INFORMATION_MESSAGE);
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
