package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.ImageProcessor;
import com.pdc.imageprocessor.ParallelProcessor;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkMode;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkOperation;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkSuiteResult;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.ModeMetrics;
import com.pdc.imageprocessor.distributed.MasterClient;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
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
                    ModeMetrics.of(trials, seqAvgMs, seqStats.minMs, seqStats.maxMs, 1.0, 100.0, 0));

            // 2. Parallel (2, 4, 8 threads)
            for (BenchmarkMode parMode : new BenchmarkMode[]{
                    BenchmarkMode.PARALLEL_2, BenchmarkMode.PARALLEL_4, BenchmarkMode.PARALLEL_8}) {
                currentStep++;
                int threads = parMode.getWorkerCount();
                notifyProgress(listener, currentStep - 1, totalSteps,
                        "Benchmarking " + op + " - " + parMode.getDisplayName() + "...");

                TrialStats parStats = measureLocal(() -> runParallel(source, op, threads), trials);
                long mismatches = countPixelMismatches(seqOutput, parStats.lastOutput);
                totalMismatches += mismatches;

                double speedup = parStats.avgMs > 0 ? seqAvgMs / parStats.avgMs : 0.0;
                double efficiency = (speedup / threads) * 100.0;

                results.get(op).put(parMode,
                        ModeMetrics.of(trials, parStats.avgMs, parStats.minMs, parStats.maxMs,
                                speedup, efficiency, mismatches));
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
                    long mismatches = countPixelMismatches(seqOutput, distOutput);
                    totalMismatches += mismatches;

                    double speedup = distAvgMs > 0 ? seqAvgMs / distAvgMs : 0.0;
                    double efficiency = (speedup / 2.0) * 100.0;
                    anyDistributedSuccess = true;

                    results.get(op).put(BenchmarkMode.DISTRIBUTED_2,
                            ModeMetrics.of(trials, distAvgMs, minMs, maxMs,
                                    speedup, efficiency, mismatches));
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
     * speedup, efficiency, and pixel mismatches) to a CSV file.
     */
    public static void exportToCsv(BenchmarkSuiteResult suite, File file) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file))) {
            writer.write("ImageWidth,ImageHeight,Trials,Operation,Mode,Status,Avg_ms,Min_ms,Max_ms,Speedup,Efficiency_Pct,Pixel_Mismatches");
            writer.newLine();

            for (BenchmarkOperation op : BenchmarkOperation.values()) {
                for (BenchmarkMode mode : BenchmarkMode.values()) {
                    ModeMetrics m = suite.getMetrics(op, mode);
                    if (m.available) {
                        writer.write(String.format(Locale.US,
                                "%d,%d,%d,\"%s\",\"%s\",OK,%.4f,%.4f,%.4f,%.4f,%.2f,%d",
                                suite.imageWidth, suite.imageHeight, m.trials,
                                op.getDisplayName(), mode.getDisplayName(),
                                m.avgMs, m.minMs, m.maxMs, m.speedup, m.efficiencyPct, m.mismatchCount));
                    } else {
                        writer.write(String.format(Locale.US,
                                "%d,%d,%d,\"%s\",\"%s\",N/A,N/A,N/A,N/A,N/A,N/A,N/A",
                                suite.imageWidth, suite.imageHeight, suite.trialsPerMode,
                                op.getDisplayName(), mode.getDisplayName()));
                    }
                    writer.newLine();
                }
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
