package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.ImageProcessor;
import com.pdc.imageprocessor.ParallelProcessor;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkMode;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkOperation;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkSuiteResult;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.ModeMetrics;
import com.pdc.imageprocessor.benchmark.ImageValidator.ValidationResult;
import com.pdc.imageprocessor.distributed.MasterClient;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs Phase 5 performance benchmarks across Sequential, Parallel (2, 4, 8 threads),
 * and Distributed (2 workers) modes for all 4 image-processing operations.
 *
 * Performs 1 warm-up run (excluded from statistics) + 5 measured trials using
 * System.nanoTime(), verifies pixel-level correctness against Sequential output,
 * and exports results to CSV.
 */
public class BenchmarkRunner {

    public static final int DEFAULT_TRIALS = 5;
    public static final int[] SCALABILITY_SIZES = {500, 1500, 3000, 5000};

    public static class ScalabilityEntry {
        public final int width;
        public final int height;
        public final BenchmarkOperation operation;
        public final BenchmarkMode mode;
        public final boolean available;
        public final String statusReason;
        public final int trials;
        public final double avgMs;
        public final double speedup;
        public final double efficiencyPct;
        public final String validationStatus;

        private ScalabilityEntry(int width, int height, BenchmarkOperation operation, BenchmarkMode mode,
                                 boolean available, String statusReason, int trials, double avgMs,
                                 double speedup, double efficiencyPct, String validationStatus) {
            this.width = width;
            this.height = height;
            this.operation = operation;
            this.mode = mode;
            this.available = available;
            this.statusReason = statusReason;
            this.trials = trials;
            this.avgMs = avgMs;
            this.speedup = speedup;
            this.efficiencyPct = efficiencyPct;
            this.validationStatus = validationStatus;
        }

        public static ScalabilityEntry ok(int width, int height, BenchmarkOperation op, BenchmarkMode mode,
                                          int trials, double avgMs, double speedup, double efficiencyPct,
                                          String validationStatus) {
            return new ScalabilityEntry(width, height, op, mode, true, "OK", trials, avgMs,
                    speedup, efficiencyPct, validationStatus);
        }

        public static ScalabilityEntry unavailable(int width, int height, BenchmarkOperation op, BenchmarkMode mode,
                                                   String reason) {
            return new ScalabilityEntry(width, height, op, mode, false, reason, 0, 0.0, 0.0, 0.0, "N/A");
        }
    }

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(int completedSteps, int totalSteps, String message);
    }

    @FunctionalInterface
    private interface TimedComputation {
        BufferedImage run() throws Exception;
    }

    /**
     * Executes the full benchmark suite on the provided image.
     */
    public static BenchmarkSuiteResult runAll(BufferedImage source, ProgressListener listener) {
        return runAll(source, DEFAULT_TRIALS,
                MasterClient.DEFAULT_HOST, MasterClient.WORKER_1_PORT,
                MasterClient.DEFAULT_HOST, MasterClient.WORKER_2_PORT,
                listener);
    }

    /**
     * Overload with configurable trials and worker endpoints (useful for testing).
     */
    public static BenchmarkSuiteResult runAll(BufferedImage source, int trials,
                                              String host1, int port1,
                                              String host2, int port2,
                                              ProgressListener listener) {
        int width = source.getWidth();
        int height = source.getHeight();
        Map<BenchmarkOperation, Map<BenchmarkMode, ModeMetrics>> results = BenchmarkResult.createEmptyDataMap();

        boolean workersOnline = MasterClient.isWorkerOnline(host1, port1)
                && MasterClient.isWorkerOnline(host2, port2);
        String distributedWarning = workersOnline ? null
                : "Workers on " + host1 + ":" + port1 + " / " + host2 + ":" + port2
                  + " are offline. Distributed benchmarks marked as N/A.";
        boolean anyDistributedSuccess = false;
        long totalMismatches = 0;

        BenchmarkOperation[] operations = BenchmarkOperation.values();
        BenchmarkMode[] modes = BenchmarkMode.values();
        int totalSteps = operations.length * modes.length;
        int currentStep = 0;

        for (BenchmarkOperation op : operations) {
            // 1. Sequential baseline
            currentStep++;
            notifyProgress(listener, currentStep - 1, totalSteps, "Benchmarking " + op + " - Sequential...");
            TrialStats seqStats = measureLocal(() -> runSequential(source, op), trials);
            BufferedImage seqOutput = seqStats.lastOutput;
            double seqAvgMs = seqStats.avgMs;

            results.get(op).put(BenchmarkMode.SEQUENTIAL,
                    ModeMetrics.of(trials, seqAvgMs, seqStats.minMs, seqStats.maxMs, 1.0, 100.0,
                            ValidationResult.selfPass(seqOutput)));

            // 2. Parallel (2, 4, 8 threads)
            for (BenchmarkMode parMode : new BenchmarkMode[]{
                    BenchmarkMode.PARALLEL_2, BenchmarkMode.PARALLEL_4, BenchmarkMode.PARALLEL_8}) {
                currentStep++;
                int threads = parMode.getWorkerCount();
                notifyProgress(listener, currentStep - 1, totalSteps,
                        "Benchmarking " + op + " - " + parMode.getDisplayName() + "...");

                TrialStats parStats = measureLocal(() -> runParallel(source, op, threads), trials);
                ValidationResult validation = ImageValidator.compare(seqOutput, parStats.lastOutput);
                if (validation.mismatchCount > 0) {
                    totalMismatches += validation.mismatchCount;
                }

                double speedup = parStats.avgMs > 0 ? seqAvgMs / parStats.avgMs : 0.0;
                double efficiency = (speedup / threads) * 100.0;

                results.get(op).put(parMode,
                        ModeMetrics.of(trials, parStats.avgMs, parStats.minMs, parStats.maxMs,
                                speedup, efficiency, validation));
            }

            // 3. Distributed (2 workers)
            currentStep++;
            notifyProgress(listener, currentStep - 1, totalSteps,
                    "Benchmarking " + op + " - Distributed (2 Workers)...");

            if (!workersOnline) {
                results.get(op).put(BenchmarkMode.DISTRIBUTED_2, ModeMetrics.unavailable());
            } else {
                try {
                    // Warm-up run (excluded from stats)
                    MasterClient.processDistributed(source, op.getProtocolOp(), op.getBrightnessDelta(),
                            host1, port1, host2, port2);

                    double sumMs = 0.0;
                    double minMs = Double.MAX_VALUE;
                    double maxMs = 0.0;
                    BufferedImage distOutput = null;

                    for (int t = 0; t < trials; t++) {
                        MasterClient.DistributedResult res = MasterClient.processDistributed(
                                source, op.getProtocolOp(), op.getBrightnessDelta(),
                                host1, port1, host2, port2);
                        double ms = res.elapsedMs;
                        sumMs += ms;
                        if (ms < minMs) minMs = ms;
                        if (ms > maxMs) maxMs = ms;
                        distOutput = res.image;
                    }

                    double distAvgMs = sumMs / trials;
                    ValidationResult validation = ImageValidator.compare(seqOutput, distOutput);
                    if (validation.mismatchCount > 0) {
                        totalMismatches += validation.mismatchCount;
                    }

                    double speedup = distAvgMs > 0 ? seqAvgMs / distAvgMs : 0.0;
                    double efficiency = (speedup / 2.0) * 100.0;
                    anyDistributedSuccess = true;

                    results.get(op).put(BenchmarkMode.DISTRIBUTED_2,
                            ModeMetrics.of(trials, distAvgMs, minMs, maxMs,
                                    speedup, efficiency, validation));
                } catch (IOException ex) {
                    workersOnline = false;
                    distributedWarning = "Distributed benchmark failed (" + ex.getMessage() + "). Remaining marked N/A.";
                    results.get(op).put(BenchmarkMode.DISTRIBUTED_2, ModeMetrics.unavailable());
                }
            }
        }

        notifyProgress(listener, totalSteps, totalSteps, "Benchmarking complete.");
        return new BenchmarkSuiteResult(width, height, trials, results,
                anyDistributedSuccess, distributedWarning, totalMismatches);
    }

    private static TrialStats measureLocal(TimedComputation computation, int trials) {
        try {
            // 1 warm-up run (excluded from statistics)
            computation.run();

            double sumMs = 0.0;
            double minMs = Double.MAX_VALUE;
            double maxMs = 0.0;
            BufferedImage lastOutput = null;

            for (int t = 0; t < trials; t++) {
                long start = System.nanoTime();
                lastOutput = computation.run();
                double ms = (System.nanoTime() - start) / 1_000_000.0;

                sumMs += ms;
                if (ms < minMs) minMs = ms;
                if (ms > maxMs) maxMs = ms;
            }

            return new TrialStats(sumMs / trials, minMs, maxMs, lastOutput);
        } catch (Exception e) {
            throw new RuntimeException("Benchmark computation failed: " + e.getMessage(), e);
        }
    }

    private static BufferedImage runSequential(BufferedImage source, BenchmarkOperation op) {
        return switch (op) {
            case GRAYSCALE -> ImageProcessor.toGrayscale(source);
            case BRIGHTNESS -> ImageProcessor.adjustBrightness(source, op.getBrightnessDelta());
            case BOX_BLUR -> ImageProcessor.boxBlur(source);
            case SOBEL_EDGE -> ImageProcessor.sobelEdgeDetection(source);
        };
    }

    private static BufferedImage runParallel(BufferedImage source, BenchmarkOperation op, int threads) {
        return switch (op) {
            case GRAYSCALE -> ParallelProcessor.toGrayscale(source, threads);
            case BRIGHTNESS -> ParallelProcessor.adjustBrightness(source, op.getBrightnessDelta(), threads);
            case BOX_BLUR -> ParallelProcessor.boxBlur(source, threads);
            case SOBEL_EDGE -> ParallelProcessor.sobelEdgeDetection(source, threads);
        };
    }

    public static long countPixelMismatches(BufferedImage expected, BufferedImage actual) {
        if (expected == null || actual == null) {
            return -1;
        }
        int w = expected.getWidth();
        int h = expected.getHeight();
        if (w != actual.getWidth() || h != actual.getHeight()) {
            return (long) w * h;
        }
        int[] expPixels = expected.getRGB(0, 0, w, h, null, 0, w);
        int[] actPixels = actual.getRGB(0, 0, w, h, null, 0, w);
        long mismatches = 0;
        for (int i = 0; i < expPixels.length; i++) {
            if (expPixels[i] != actPixels[i]) {
                mismatches++;
            }
        }
        return mismatches;
    }

    /**
     * Exports all benchmark metrics (including image dimensions, min/avg/max, trials,
     * speedup, efficiency, and Phase 6A correctness validation metrics) to a CSV file.
     */
    public static void exportToCsv(BenchmarkSuiteResult suite, File file) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file))) {
            writer.write("ImageWidth,ImageHeight,Trials,Operation,Mode,Status,Avg_ms,Min_ms,Max_ms,Speedup,Efficiency_Pct,Pixel_Mismatches,MSE,Max_Channel_Diff,Matching_Pixel_Pct,Validation_Status");
            writer.newLine();

            for (BenchmarkOperation op : BenchmarkOperation.values()) {
                for (BenchmarkMode mode : BenchmarkMode.values()) {
                    ModeMetrics m = suite.getMetrics(op, mode);
                    if (m.available) {
                        writer.write(String.format(Locale.US,
                                "%d,%d,%d,\"%s\",\"%s\",OK,%.4f,%.4f,%.4f,%.4f,%.2f,%d,%.6f,%d,%.4f,%s",
                                suite.imageWidth, suite.imageHeight, m.trials,
                                op.getDisplayName(), mode.getDisplayName(),
                                m.avgMs, m.minMs, m.maxMs, m.speedup, m.efficiencyPct,
                                m.mismatchCount, m.mse, m.maxChannelDiff, m.matchingPixelPct, m.validationStatus));
                    } else {
                        writer.write(String.format(Locale.US,
                                "%d,%d,%d,\"%s\",\"%s\",N/A,N/A,N/A,N/A,N/A,N/A,N/A,N/A,N/A,N/A,N/A",
                                suite.imageWidth, suite.imageHeight, suite.trialsPerMode,
                                op.getDisplayName(), mode.getDisplayName()));
                    }
                    writer.newLine();
                }
            }
        }
    }

    /**
     * Phase 6D: Benchmarks synthetic images across multiple sizes (e.g., 500, 1500,
     * 3000, 5000) with 1 warm-up + measured trials, guarding against OutOfMemoryError
     * and socket timeouts by recording unavailable entries as N/A with the reason.
     */
    public static List<ScalabilityEntry> runScalabilitySuite(
            BenchmarkOperation op, int[] sizes, int trials,
            String host1, int port1, String host2, int port2,
            ProgressListener listener) {

        List<ScalabilityEntry> entries = new ArrayList<>();
        BenchmarkMode[] modes = BenchmarkMode.values();
        int totalSteps = sizes.length * modes.length;
        int step = 0;

        boolean workersOnline = MasterClient.isWorkerOnline(host1, port1)
                && MasterClient.isWorkerOnline(host2, port2);

        for (int size : sizes) {
            BufferedImage synthetic = null;
            String allocError = null;
            try {
                synthetic = generateSyntheticImage(size, size);
            } catch (OutOfMemoryError oom) {
                allocError = "OutOfMemoryError allocating " + size + "x" + size;
                System.gc();
            } catch (RuntimeException ex) {
                allocError = ex.getClass().getSimpleName() + " allocating " + size + "x" + size;
            }

            if (synthetic == null) {
                for (BenchmarkMode mode : modes) {
                    step++;
                    notifyProgress(listener, step, totalSteps,
                            size + "x" + size + " " + mode.getDisplayName() + " -> N/A");
                    entries.add(ScalabilityEntry.unavailable(size, size, op, mode, allocError));
                }
                continue;
            }

            // 1. Sequential
            step++;
            notifyProgress(listener, step - 1, totalSteps,
                    String.format("Scalability %dx%d: %s - Sequential...", size, size, op));
            double seqAvgMs = -1.0;
            BufferedImage seqOutput = null;
            try {
                final BufferedImage srcRef = synthetic;
                TrialStats seqStats = measureLocal(() -> runSequential(srcRef, op), trials);
                seqAvgMs = seqStats.avgMs;
                seqOutput = seqStats.lastOutput;
                entries.add(ScalabilityEntry.ok(size, size, op, BenchmarkMode.SEQUENTIAL,
                        trials, seqAvgMs, 1.0, 100.0, "PASS"));
            } catch (OutOfMemoryError oom) {
                System.gc();
                entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.SEQUENTIAL, "OutOfMemoryError"));
            } catch (Throwable t) {
                entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.SEQUENTIAL, t.getMessage()));
            }

            // 2. Parallel (2, 4, 8 threads)
            for (BenchmarkMode parMode : new BenchmarkMode[]{
                    BenchmarkMode.PARALLEL_2, BenchmarkMode.PARALLEL_4, BenchmarkMode.PARALLEL_8}) {
                step++;
                int threads = parMode.getWorkerCount();
                notifyProgress(listener, step - 1, totalSteps,
                        String.format("Scalability %dx%d: %s - %s...", size, size, op, parMode.getDisplayName()));
                try {
                    final BufferedImage srcRef = synthetic;
                    TrialStats parStats = measureLocal(() -> runParallel(srcRef, op, threads), trials);
                    String valStatus = (seqOutput != null)
                            ? ImageValidator.compare(seqOutput, parStats.lastOutput).status
                            : "N/A";
                    double speedup = (seqAvgMs > 0 && parStats.avgMs > 0) ? (seqAvgMs / parStats.avgMs) : 0.0;
                    double eff = (speedup > 0) ? (speedup / threads) * 100.0 : 0.0;
                    entries.add(ScalabilityEntry.ok(size, size, op, parMode, trials, parStats.avgMs, speedup, eff, valStatus));
                } catch (OutOfMemoryError oom) {
                    System.gc();
                    entries.add(ScalabilityEntry.unavailable(size, size, op, parMode, "OutOfMemoryError"));
                } catch (Throwable t) {
                    entries.add(ScalabilityEntry.unavailable(size, size, op, parMode, t.getMessage()));
                }
            }

            // 3. Distributed (2 workers)
            step++;
            notifyProgress(listener, step - 1, totalSteps,
                    String.format("Scalability %dx%d: %s - Distributed...", size, size, op));
            if (!workersOnline) {
                entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.DISTRIBUTED_2, "Workers offline"));
            } else {
                try {
                    // Warm-up
                    MasterClient.processDistributed(synthetic, op.getProtocolOp(), op.getBrightnessDelta(),
                            host1, port1, host2, port2);
                    double sumMs = 0.0;
                    BufferedImage distOut = null;
                    for (int t = 0; t < trials; t++) {
                        MasterClient.DistributedResult res = MasterClient.processDistributed(
                                synthetic, op.getProtocolOp(), op.getBrightnessDelta(),
                                host1, port1, host2, port2);
                        sumMs += res.elapsedMs;
                        distOut = res.image;
                    }
                    double distAvgMs = sumMs / trials;
                    String valStatus = (seqOutput != null)
                            ? ImageValidator.compare(seqOutput, distOut).status
                            : "N/A";
                    double speedup = (seqAvgMs > 0 && distAvgMs > 0) ? (seqAvgMs / distAvgMs) : 0.0;
                    double eff = (speedup > 0) ? (speedup / 2.0) * 100.0 : 0.0;
                    entries.add(ScalabilityEntry.ok(size, size, op, BenchmarkMode.DISTRIBUTED_2,
                            trials, distAvgMs, speedup, eff, valStatus));
                } catch (OutOfMemoryError oom) {
                    System.gc();
                    entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.DISTRIBUTED_2, "OutOfMemoryError"));
                } catch (IOException ioEx) {
                    entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.DISTRIBUTED_2,
                            "Socket/Timeout: " + ioEx.getMessage()));
                } catch (Throwable t) {
                    entries.add(ScalabilityEntry.unavailable(size, size, op, BenchmarkMode.DISTRIBUTED_2, t.getMessage()));
                }
            }

            // Release large buffers between sizes
            seqOutput = null;
            synthetic = null;
            System.gc();
        }

        notifyProgress(listener, totalSteps, totalSteps, "Scalability suite complete.");
        return entries;
    }

    public static BufferedImage generateSyntheticImage(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int r = (x * 7 + y * 3) & 0xFF;
                int g = (x * 5 + y * 11) & 0xFF;
                int b = ((x ^ y) * 13) & 0xFF;
                pixels[row + x] = (0xFF << 24) | (r << 16) | (g << 8) | b;
            }
        }
        img.setRGB(0, 0, width, height, pixels, 0, width);
        return img;
    }

    public static void exportScalabilityToCsv(List<ScalabilityEntry> entries, File file) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file))) {
            writer.write("ImageWidth,ImageHeight,Operation,Mode,Status,Reason,Trials,Avg_ms,Speedup,Efficiency_Pct,Validation_Status");
            writer.newLine();
            for (ScalabilityEntry e : entries) {
                if (e.available) {
                    writer.write(String.format(Locale.US,
                            "%d,%d,\"%s\",\"%s\",OK,\"%s\",%d,%.4f,%.4f,%.2f,%s",
                            e.width, e.height, e.operation.getDisplayName(), e.mode.getDisplayName(),
                            e.statusReason, e.trials, e.avgMs, e.speedup, e.efficiencyPct, e.validationStatus));
                } else {
                    String safeReason = e.statusReason == null ? "Unavailable" : e.statusReason.replace("\"", "'");
                    writer.write(String.format(Locale.US,
                            "%d,%d,\"%s\",\"%s\",N/A,\"%s\",0,N/A,N/A,N/A,N/A",
                            e.width, e.height, e.operation.getDisplayName(), e.mode.getDisplayName(), safeReason));
                }
                writer.newLine();
            }
        }
    }

    private static void notifyProgress(ProgressListener listener, int completed, int total, String message) {
        if (listener != null) {
            listener.onProgress(completed, total, message);
        }
    }

    private static class TrialStats {
        final double avgMs;
        final double minMs;
        final double maxMs;
        final BufferedImage lastOutput;

        TrialStats(double avgMs, double minMs, double maxMs, BufferedImage lastOutput) {
            this.avgMs = avgMs;
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.lastOutput = lastOutput;
        }
    }
}
