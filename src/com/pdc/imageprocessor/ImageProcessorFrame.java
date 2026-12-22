package com.pdc.imageprocessor;

import com.pdc.imageprocessor.benchmark.BenchmarkDialog;
import com.pdc.imageprocessor.distributed.DistributedProtocol;
import com.pdc.imageprocessor.distributed.MasterClient;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Main Swing window for the Image Processing System (Phases 1, 2, 3 & 4).
 * Displays the original and processed images side by side, provides sequential,
 * parallel, and distributed (2-worker socket) controls, and benchmarks Speedup/Efficiency.
 */
public class ImageProcessorFrame extends JFrame {

    private static final int BRIGHTNESS_STEP = 25;

    public enum FilterOperation {
        GRAYSCALE("Grayscale"),
        BRIGHTNESS_UP("Brightness (+25)"),
        BRIGHTNESS_DOWN("Brightness (-25)"),
        BOX_BLUR("Box Blur (3x3)"),
        SOBEL_EDGE("Sobel Edge Detection");

        private final String displayName;

        FilterOperation(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private BufferedImage originalImage;
    private BufferedImage processedImage;
    private double lastSequentialTimeMs;
    private final Map<FilterOperation, Double> sequentialBaselines = new EnumMap<>(FilterOperation.class);

    private final ImageDisplayPanel originalPanel;
    private final ImageDisplayPanel processedPanel;
    private final JComboBox<FilterOperation> operationSelector;
    private final JComboBox<Integer> threadSelector;
    private final JCheckBox threeTrialCheckBox;
    private final JButton runParallelButton;
    private final JComboBox<MasterClient.LoadBalanceMode> loadBalanceSelector;
    private final JButton checkWorkersButton;
    private final JButton runDistributedButton;
    private final JLabel worker1StatusLabel;
    private final JLabel worker2StatusLabel;
    private final JLabel sequentialTimeLabel;
    private final JLabel parallelTimeLabel;
    private final JLabel speedupLabel;
    private final JLabel efficiencyLabel;
    private final JLabel distributedTimeLabel;
    private final JLabel distributedSpeedupLabel;
    private final JLabel distributedEfficiencyLabel;
    private final JLabel statusLabel;
    private final JTextArea recoveryLogArea;
    private volatile boolean healthCheckInFlight;
    private Boolean lastWorker1Online;
    private Boolean lastWorker2Online;

    public ImageProcessorFrame() {
        setTitle("Parallel & Distributed Image Processing System - Phase 5");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(1120, 740));
        setLocationRelativeTo(null); // Center window on screen

        // Main container with padding
        JPanel rootPanel = new JPanel(new BorderLayout(12, 12));
        rootPanel.setBorder(new EmptyBorder(14, 14, 14, 14));
        setContentPane(rootPanel);

        // 1. Header / Application Title
        JLabel titleLabel = new JLabel("Image Processing System (Phase 5: Benchmarking & Visualization)", SwingConstants.CENTER);
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 20));
        titleLabel.setBorder(new EmptyBorder(4, 0, 8, 0));
        rootPanel.add(titleLabel, BorderLayout.NORTH);

        // 2. Center: Side-by-side Original and Processed Image Display Areas
        JPanel imagesContainer = new JPanel(new GridLayout(1, 2, 16, 0));

        originalPanel = new ImageDisplayPanel("Original Image", "No image uploaded");
        processedPanel = new ImageDisplayPanel("Processed Image", "Apply a filter to see the result");

        imagesContainer.add(originalPanel);
        imagesContainer.add(processedPanel);
        rootPanel.add(imagesContainer, BorderLayout.CENTER);

        // 3. Bottom: Sequential, Parallel & Distributed Controls + Benchmark Metrics + Status Bar
        JPanel bottomPanel = new JPanel(new BorderLayout(0, 8));

        JPanel controlsWrapper = new JPanel(new GridLayout(3, 1, 0, 6));

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 4));
        JButton uploadButton = new JButton("Upload Image");
        JButton grayscaleButton = new JButton("Grayscale");
        JButton brightnessUpButton = new JButton("Brightness +");
        JButton brightnessDownButton = new JButton("Brightness -");
        JButton boxBlurButton = new JButton("Box Blur");
        JButton edgeDetectionButton = new JButton("Edge Detection");
        JButton resetButton = new JButton("Reset");

        buttonPanel.add(uploadButton);
        buttonPanel.add(grayscaleButton);
        buttonPanel.add(brightnessUpButton);
        buttonPanel.add(brightnessDownButton);
        buttonPanel.add(boxBlurButton);
        buttonPanel.add(edgeDetectionButton);
        buttonPanel.add(resetButton);

        JPanel parallelPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 4));
        parallelPanel.setBorder(BorderFactory.createTitledBorder("Parallel Execution (Shared Operation Selector)"));
        operationSelector = new JComboBox<>(FilterOperation.values());
        threadSelector = new JComboBox<>(new Integer[]{2, 4, 8});
        threeTrialCheckBox = new JCheckBox("3-Trial Avg");
        runParallelButton = new JButton("Run Parallel");

        parallelPanel.add(new JLabel("Operation:"));
        parallelPanel.add(operationSelector);
        parallelPanel.add(new JLabel("Threads:"));
        parallelPanel.add(threadSelector);
        parallelPanel.add(threeTrialCheckBox);
        parallelPanel.add(runParallelButton);

        JPanel distributedPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 4));
        distributedPanel.setBorder(BorderFactory.createTitledBorder("Distributed Execution (2 Local Workers) & Benchmarking"));
        worker1StatusLabel = new JLabel("Worker 1 (5001): Unknown");
        worker2StatusLabel = new JLabel("Worker 2 (5002): Unknown");
        loadBalanceSelector = new JComboBox<>(MasterClient.LoadBalanceMode.values());
        checkWorkersButton = new JButton("Check Workers");
        runDistributedButton = new JButton("Run Distributed (2 Workers)");
        JButton benchmarkSuiteButton = new JButton("Benchmark Suite & Graphs");

        distributedPanel.add(worker1StatusLabel);
        distributedPanel.add(worker2StatusLabel);
        distributedPanel.add(new JLabel("Split:"));
        distributedPanel.add(loadBalanceSelector);
        distributedPanel.add(checkWorkersButton);
        distributedPanel.add(runDistributedButton);
        distributedPanel.add(benchmarkSuiteButton);

        controlsWrapper.add(buttonPanel);
        controlsWrapper.add(parallelPanel);
        controlsWrapper.add(distributedPanel);

        JPanel infoPanel = new JPanel(new GridLayout(3, 1, 0, 4));

        JPanel parallelMetricsPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 18, 2));
        Font metricFont = new Font("SansSerif", Font.BOLD, 13);

        sequentialTimeLabel = new JLabel("Sequential Processing Time: -- ms");
        sequentialTimeLabel.setFont(metricFont);
        sequentialTimeLabel.setForeground(new Color(30, 80, 140));

        parallelTimeLabel = new JLabel("Parallel Processing Time: -- ms");
        parallelTimeLabel.setFont(metricFont);
        parallelTimeLabel.setForeground(new Color(25, 115, 65));

        speedupLabel = new JLabel("Speedup: N/A");
        speedupLabel.setFont(metricFont);
        speedupLabel.setForeground(new Color(120, 60, 150));

        efficiencyLabel = new JLabel("Efficiency: N/A");
        efficiencyLabel.setFont(metricFont);
        efficiencyLabel.setForeground(new Color(150, 80, 20));

        parallelMetricsPanel.add(sequentialTimeLabel);
        parallelMetricsPanel.add(parallelTimeLabel);
        parallelMetricsPanel.add(speedupLabel);
        parallelMetricsPanel.add(efficiencyLabel);

        JPanel distributedMetricsPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 18, 2));
        distributedTimeLabel = new JLabel("Distributed Execution Time: -- ms");
        distributedTimeLabel.setFont(metricFont);
        distributedTimeLabel.setForeground(new Color(0, 105, 145));

        distributedSpeedupLabel = new JLabel("Distributed Speedup: N/A");
        distributedSpeedupLabel.setFont(metricFont);
        distributedSpeedupLabel.setForeground(new Color(120, 60, 150));

        distributedEfficiencyLabel = new JLabel("Distributed Efficiency: N/A");
        distributedEfficiencyLabel.setFont(metricFont);
        distributedEfficiencyLabel.setForeground(new Color(150, 80, 20));

        distributedMetricsPanel.add(distributedTimeLabel);
        distributedMetricsPanel.add(distributedSpeedupLabel);
        distributedMetricsPanel.add(distributedEfficiencyLabel);

        statusLabel = new JLabel("Ready. Please upload a JPG or PNG image.", SwingConstants.CENTER);
        statusLabel.setForeground(new Color(80, 80, 80));

        infoPanel.add(parallelMetricsPanel);
        infoPanel.add(distributedMetricsPanel);
        infoPanel.add(statusLabel);

        recoveryLogArea = new JTextArea(3, 80);
        recoveryLogArea.setEditable(false);
        recoveryLogArea.setFont(new Font("Monospaced", Font.PLAIN, 11));
        JScrollPane logScroll = new JScrollPane(recoveryLogArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Distributed Health & Recovery Log"));

        JPanel southContainer = new JPanel(new BorderLayout(0, 6));
        southContainer.add(infoPanel, BorderLayout.NORTH);
        southContainer.add(logScroll, BorderLayout.CENTER);

        bottomPanel.add(controlsWrapper, BorderLayout.CENTER);
        bottomPanel.add(southContainer, BorderLayout.SOUTH);
        rootPanel.add(bottomPanel, BorderLayout.SOUTH);

        // Wire up sequential button actions
        uploadButton.addActionListener(e -> handleUpload());
        grayscaleButton.addActionListener(e -> applySequentialFilter(FilterOperation.GRAYSCALE, ImageProcessor::toGrayscale));
        brightnessUpButton.addActionListener(e -> applySequentialFilter(FilterOperation.BRIGHTNESS_UP, img -> ImageProcessor.adjustBrightness(img, BRIGHTNESS_STEP)));
        brightnessDownButton.addActionListener(e -> applySequentialFilter(FilterOperation.BRIGHTNESS_DOWN, img -> ImageProcessor.adjustBrightness(img, -BRIGHTNESS_STEP)));
        boxBlurButton.addActionListener(e -> applySequentialFilter(FilterOperation.BOX_BLUR, ImageProcessor::boxBlur));
        edgeDetectionButton.addActionListener(e -> applySequentialFilter(FilterOperation.SOBEL_EDGE, ImageProcessor::sobelEdgeDetection));
        resetButton.addActionListener(e -> handleReset());

        // Wire up parallel, distributed & benchmark actions
        runParallelButton.addActionListener(e -> handleRunParallel());
        checkWorkersButton.addActionListener(e -> handleCheckWorkers());
        runDistributedButton.addActionListener(e -> handleRunDistributed());
        benchmarkSuiteButton.addActionListener(e -> handleOpenBenchmarkSuite());

        // Lightweight non-blocking heartbeat timer (every 5 seconds)
        Timer heartbeatTimer = new Timer(5000, e -> checkWorkersAsync(false));
        heartbeatTimer.setRepeats(true);
        heartbeatTimer.start();
    }

    /**
     * Opens a file chooser for JPG and PNG files and loads the selected image.
     */
    private void handleUpload() {
        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Select a JPG or PNG Image");
        fileChooser.setAcceptAllFileFilterUsed(false);
        fileChooser.addChoosableFileFilter(
                new FileNameExtensionFilter("Image Files (*.jpg, *.jpeg, *.png)", "jpg", "jpeg", "png")
        );

        int choice = fileChooser.showOpenDialog(this);
        if (choice != JFileChooser.APPROVE_OPTION) {
            return; // User cancelled
        }

        File selectedFile = fileChooser.getSelectedFile();
        if (!isSupportedImageExtension(selectedFile.getName())) {
            showError("Unsupported file format. Please select a valid JPG or PNG image.");
            return;
        }

        try {
            BufferedImage loaded = ImageIO.read(selectedFile);
            if (loaded == null) {
                showError("Could not decode the selected file. It may be corrupted or not a valid image.");
                return;
            }

            originalImage = loaded;
            processedImage = ImageProcessor.copyImage(originalImage);
            lastSequentialTimeMs = 0.0;
            sequentialBaselines.clear();

            originalPanel.setImage(originalImage);
            processedPanel.setImage(processedImage);
            sequentialTimeLabel.setText("Sequential Processing Time: -- ms");
            parallelTimeLabel.setText("Parallel Processing Time: -- ms");
            speedupLabel.setText("Speedup: N/A");
            efficiencyLabel.setText("Efficiency: N/A");
            distributedTimeLabel.setText("Distributed Execution Time: -- ms");
            distributedSpeedupLabel.setText("Distributed Speedup: N/A");
            distributedEfficiencyLabel.setText("Distributed Efficiency: N/A");

            statusLabel.setText(String.format(
                    "Loaded: %s (%d x %d px)",
                    selectedFile.getName(),
                    originalImage.getWidth(),
                    originalImage.getHeight()
            ));
        } catch (IOException ex) {
            showError("Failed to read image file: " + ex.getMessage());
        }
    }

    /**
     * Runs a sequential image-processing filter, measuring ONLY the filter
     * computation time with System.nanoTime() and storing the per-operation baseline.
     */
    private void applySequentialFilter(FilterOperation operation, UnaryOperator<BufferedImage> filter) {
        if (!ensureImageLoaded()) {
            return;
        }

        long startNanos = System.nanoTime();
        BufferedImage output = filter.apply(processedImage);
        long elapsedNanos = System.nanoTime() - startNanos;

        lastSequentialTimeMs = elapsedNanos / 1_000_000.0;
        sequentialBaselines.put(operation, lastSequentialTimeMs);

        processedImage = output;
        processedPanel.setImage(processedImage);
        operationSelector.setSelectedItem(operation);

        sequentialTimeLabel.setText(String.format("Sequential Processing Time: %.2f ms", lastSequentialTimeMs));
        parallelTimeLabel.setText("Parallel Processing Time: -- ms");
        speedupLabel.setText("Speedup: N/A");
        efficiencyLabel.setText("Efficiency: N/A");
        statusLabel.setText("Applied Sequential " + operation + ".");
    }

    /**
     * Runs the selected parallel filter off the Swing EDT via SwingWorker so the UI stays responsive.
     */
    private void handleRunParallel() {
        if (!ensureImageLoaded()) {
            return;
        }

        FilterOperation operation = (FilterOperation) operationSelector.getSelectedItem();
        Integer selectedThreads = (Integer) threadSelector.getSelectedItem();
        if (operation == null || selectedThreads == null) {
            return;
        }

        final int threads = selectedThreads;
        final int trials = threeTrialCheckBox.isSelected() ? 3 : 1;
        final BufferedImage inputSnapshot = processedImage;

        runParallelButton.setEnabled(false);
        statusLabel.setText(String.format("Running Parallel %s (%d threads, %d trial(s))...", operation, threads, trials));

        SwingWorker<ParallelBenchmarkResult, Void> worker = new SwingWorker<>() {
            @Override
            protected ParallelBenchmarkResult doInBackground() {
                long totalNanos = 0L;
                BufferedImage output = null;

                for (int i = 0; i < trials; i++) {
                    long startNanos = System.nanoTime();
                    output = runParallelOperation(operation, inputSnapshot, threads);
                    totalNanos += (System.nanoTime() - startNanos);
                }

                double avgMs = totalNanos / (trials * 1_000_000.0);
                return new ParallelBenchmarkResult(output, avgMs);
            }

            @Override
            protected void done() {
                runParallelButton.setEnabled(true);
                try {
                    ParallelBenchmarkResult result = get();
                    processedImage = result.image;
                    processedPanel.setImage(processedImage);

                    parallelTimeLabel.setText(String.format(
                            "Parallel Processing Time: %.2f ms%s",
                            result.avgTimeMs,
                            trials > 1 ? " (3-trial avg)" : ""
                    ));

                    Double seqBaselineMs = sequentialBaselines.get(operation);
                    if (seqBaselineMs != null && result.avgTimeMs > 0.0) {
                        double speedup = seqBaselineMs / result.avgTimeMs;
                        double efficiency = (speedup / threads) * 100.0;
                        sequentialTimeLabel.setText(String.format("Sequential Processing Time: %.2f ms", seqBaselineMs));
                        speedupLabel.setText(String.format("Speedup: %.2fx", speedup));
                        efficiencyLabel.setText(String.format("Efficiency: %.1f%%", efficiency));
                    } else {
                        speedupLabel.setText("Speedup: N/A");
                        efficiencyLabel.setText("Efficiency: N/A");
                    }

                    statusLabel.setText(String.format("Applied Parallel %s (%d threads).", operation, threads));
                } catch (Exception ex) {
                    showError("Parallel processing failed: " + ex.getMessage());
                    statusLabel.setText("Parallel processing failed.");
                }
            }
        };

        worker.execute();
    }

    private BufferedImage runParallelOperation(FilterOperation operation, BufferedImage input, int threads) {
        return switch (operation) {
            case GRAYSCALE -> ParallelProcessor.toGrayscale(input, threads);
            case BRIGHTNESS_UP -> ParallelProcessor.adjustBrightness(input, BRIGHTNESS_STEP, threads);
            case BRIGHTNESS_DOWN -> ParallelProcessor.adjustBrightness(input, -BRIGHTNESS_STEP, threads);
            case BOX_BLUR -> ParallelProcessor.boxBlur(input, threads);
            case SOBEL_EDGE -> ParallelProcessor.sobelEdgeDetection(input, threads);
        };
    }

    private static class ParallelBenchmarkResult {
        final BufferedImage image;
        final double avgTimeMs;

        ParallelBenchmarkResult(BufferedImage image, double avgTimeMs) {
            this.image = image;
            this.avgTimeMs = avgTimeMs;
        }
    }

    private void handleOpenBenchmarkSuite() {
        if (!ensureImageLoaded()) {
            return;
        }
        BenchmarkDialog dialog = new BenchmarkDialog(this, originalImage);
        dialog.setVisible(true);
    }

    /**
     * Checks connectivity & heartbeat latency to Worker 1 (localhost:5001) and
     * Worker 2 (localhost:5002) off the Swing EDT.
     */
    private void handleCheckWorkers() {
        checkWorkersAsync(true);
    }

    private void checkWorkersAsync(boolean userTriggered) {
        if (healthCheckInFlight) {
            return;
        }
        healthCheckInFlight = true;
        if (userTriggered) {
            checkWorkersButton.setEnabled(false);
            statusLabel.setText("Checking worker heartbeats...");
        }

        SwingWorker<MasterClient.WorkerHealth[], Void> worker = new SwingWorker<>() {
            @Override
            protected MasterClient.WorkerHealth[] doInBackground() {
                MasterClient.WorkerHealth w1 = MasterClient.checkWorkerHealth(
                        MasterClient.DEFAULT_HOST, MasterClient.WORKER_1_PORT);
                MasterClient.WorkerHealth w2 = MasterClient.checkWorkerHealth(
                        MasterClient.DEFAULT_HOST, MasterClient.WORKER_2_PORT);
                return new MasterClient.WorkerHealth[]{w1, w2};
            }

            @Override
            protected void done() {
                healthCheckInFlight = false;
                if (userTriggered) {
                    checkWorkersButton.setEnabled(true);
                }
                try {
                    MasterClient.WorkerHealth[] health = get();
                    updateWorkerHealthLabel(worker1StatusLabel, "Worker 1 (5001)", health[0]);
                    updateWorkerHealthLabel(worker2StatusLabel, "Worker 2 (5002)", health[1]);

                    if (lastWorker1Online == null || lastWorker1Online != health[0].online) {
                        appendRecoveryLog("Heartbeat: Worker 1 (5001) is now " + health[0].toStatusString());
                        lastWorker1Online = health[0].online;
                    }
                    if (lastWorker2Online == null || lastWorker2Online != health[1].online) {
                        appendRecoveryLog("Heartbeat: Worker 2 (5002) is now " + health[1].toStatusString());
                        lastWorker2Online = health[1].online;
                    }

                    if (userTriggered) {
                        statusLabel.setText(health[0].online && health[1].online
                                ? "Both workers are online and responding to heartbeats."
                                : (health[0].online || health[1].online
                                        ? "One worker is online; failover to surviving worker is active."
                                        : "Both workers are offline. Start WorkerServer processes first."));
                    }
                } catch (Exception ex) {
                    if (userTriggered) {
                        statusLabel.setText("Failed to check worker status.");
                    }
                }
            }
        };

        worker.execute();
    }

    private void updateWorkerHealthLabel(JLabel label, String prefix, MasterClient.WorkerHealth health) {
        if (health.online) {
            label.setText(prefix + ": " + health.toStatusString());
            label.setForeground(new Color(25, 130, 60));
        } else {
            label.setText(prefix + ": Offline");
            label.setForeground(new Color(180, 40, 40));
        }
    }

    private void appendRecoveryLog(String message) {
        recoveryLogArea.append(message + "\n");
        recoveryLogArea.setCaretPosition(recoveryLogArea.getDocument().getLength());
    }

    /**
     * Runs the selected operation across 2 local WorkerServer processes off the Swing EDT.
     */
    private void handleRunDistributed() {
        if (!ensureImageLoaded()) {
            return;
        }

        FilterOperation operation = (FilterOperation) operationSelector.getSelectedItem();
        MasterClient.LoadBalanceMode lbMode = (MasterClient.LoadBalanceMode) loadBalanceSelector.getSelectedItem();
        if (operation == null || lbMode == null) {
            return;
        }

        final int opCode = toProtocolOp(operation);
        final int delta = (operation == FilterOperation.BRIGHTNESS_UP) ? BRIGHTNESS_STEP
                : (operation == FilterOperation.BRIGHTNESS_DOWN ? -BRIGHTNESS_STEP : 0);
        final BufferedImage inputSnapshot = processedImage;

        runDistributedButton.setEnabled(false);
        statusLabel.setText("Running Distributed " + operation + " [" + lbMode + "]...");

        SwingWorker<MasterClient.DistributedResult, Void> worker = new SwingWorker<>() {
            @Override
            protected MasterClient.DistributedResult doInBackground() throws Exception {
                return MasterClient.processDistributed(inputSnapshot, opCode, delta, lbMode);
            }

            @Override
            protected void done() {
                runDistributedButton.setEnabled(true);
                try {
                    MasterClient.DistributedResult result = get();
                    processedImage = result.image;
                    processedPanel.setImage(processedImage);

                    for (String event : result.eventLog) {
                        appendRecoveryLog(event);
                    }
                    appendRecoveryLog(String.format(
                            "Telemetry [%s]: W1=%d rows (%.2f ms), W2=%d rows (%.2f ms), Total=%.2f ms",
                            result.loadBalanceMode.name(),
                            result.worker1Rows, result.worker1TimeMs,
                            result.worker2Rows, result.worker2TimeMs,
                            result.elapsedMs));
                    checkWorkersAsync(false);

                    distributedTimeLabel.setText(String.format("Distributed Execution Time: %.2f ms", result.elapsedMs));

                    Double seqBaselineMs = sequentialBaselines.get(operation);
                    if (seqBaselineMs != null && result.elapsedMs > 0.0) {
                        double speedup = seqBaselineMs / result.elapsedMs;
                        double efficiency = (speedup / 2.0) * 100.0;
                        sequentialTimeLabel.setText(String.format("Sequential Processing Time: %.2f ms", seqBaselineMs));
                        distributedSpeedupLabel.setText(String.format("Distributed Speedup: %.2fx", speedup));
                        distributedEfficiencyLabel.setText(String.format("Distributed Efficiency: %.1f%%", efficiency));
                    } else {
                        distributedSpeedupLabel.setText("Distributed Speedup: N/A");
                        distributedEfficiencyLabel.setText("Distributed Efficiency: N/A");
                    }

                    statusLabel.setText(result.recovered
                            ? "Applied Distributed " + operation + " (Recovered via worker failover)."
                            : "Applied Distributed " + operation + " (2 workers).");
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    appendRecoveryLog("Distributed job failed: " + cause.getMessage());
                    showError("Distributed processing failed:\n" + cause.getMessage()
                            + "\n\nMake sure at least one WorkerServer is running on port 5001 or 5002.");
                    statusLabel.setText("Distributed processing failed (all workers unreachable).");
                    checkWorkersAsync(false);
                }
            }
        };

        worker.execute();
    }

    private int toProtocolOp(FilterOperation operation) {
        return switch (operation) {
            case GRAYSCALE -> DistributedProtocol.OP_GRAYSCALE;
            case BRIGHTNESS_UP, BRIGHTNESS_DOWN -> DistributedProtocol.OP_BRIGHTNESS;
            case BOX_BLUR -> DistributedProtocol.OP_BOX_BLUR;
            case SOBEL_EDGE -> DistributedProtocol.OP_SOBEL_EDGE;
        };
    }

    /**
     * Restores the processed image back to the original uploaded image.
     * Keeps per-operation sequential baselines for the current image so users can
     * reset and benchmark parallel/distributed execution against the same original image.
     */
    private void handleReset() {
        if (!ensureImageLoaded()) {
            return;
        }

        processedImage = ImageProcessor.copyImage(originalImage);
        processedPanel.setImage(processedImage);
        parallelTimeLabel.setText("Parallel Processing Time: -- ms");
        speedupLabel.setText("Speedup: N/A");
        efficiencyLabel.setText("Efficiency: N/A");
        distributedTimeLabel.setText("Distributed Execution Time: -- ms");
        distributedSpeedupLabel.setText("Distributed Speedup: N/A");
        distributedEfficiencyLabel.setText("Distributed Efficiency: N/A");
        statusLabel.setText("Reset image to original.");
    }

    /**
     * Returns the most recent sequential processing time in milliseconds
     * for reuse as the baseline in Phase 3 speedup calculations.
     */
    public double getLastSequentialTimeMs() {
        return lastSequentialTimeMs;
    }

    /**
     * Verifies that an image has been uploaded before running a filter or reset.
     */
    private boolean ensureImageLoaded() {
        if (originalImage == null || processedImage == null) {
            JOptionPane.showMessageDialog(
                    this,
                    "Please upload an image first.",
                    "No Image Selected",
                    JOptionPane.WARNING_MESSAGE
            );
            return false;
        }
        return true;
    }

    private boolean isSupportedImageExtension(String fileName) {
        String lower = fileName.toLowerCase();
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png");
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "Error", JOptionPane.ERROR_MESSAGE);
    }

    /**
     * Custom panel that scales and centers a BufferedImage while preserving its aspect ratio.
     */
    private static class ImageDisplayPanel extends JPanel {
        private BufferedImage image;
        private final String placeholderText;

        public ImageDisplayPanel(String title, String placeholderText) {
            this.placeholderText = placeholderText;
            setLayout(new BorderLayout());
            setBackground(new Color(245, 245, 245));
            setBorder(BorderFactory.createTitledBorder(title));
        }

        public void setImage(BufferedImage image) {
            this.image = image;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);

            int padding = 16;
            int availWidth = getWidth() - padding * 2;
            int availHeight = getHeight() - padding * 2 - 12; // Account for titled border

            if (image == null) {
                g.setColor(Color.GRAY);
                int textWidth = g.getFontMetrics().stringWidth(placeholderText);
                g.drawString(placeholderText, (getWidth() - textWidth) / 2, getHeight() / 2);
                return;
            }

            if (availWidth <= 0 || availHeight <= 0) {
                return;
            }

            // Scale proportionally to fit inside the panel
            double scaleX = (double) availWidth / image.getWidth();
            double scaleY = (double) availHeight / image.getHeight();
            double scale = Math.min(scaleX, scaleY);

            int drawWidth = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int drawHeight = Math.max(1, (int) Math.round(image.getHeight() * scale));

            int x = (getWidth() - drawWidth) / 2;
            int y = (getHeight() - drawHeight) / 2 + 6;

            Graphics2D g2d = (Graphics2D) g.create();
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.drawImage(image, x, y, drawWidth, drawHeight, null);
            g2d.dispose();
        }
    }
}
