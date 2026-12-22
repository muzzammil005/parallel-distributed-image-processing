package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.distributed.DistributedProtocol;

import java.util.EnumMap;
import java.util.Map;

/**
 * Data structures holding Phase 5 benchmark measurements, speedup/efficiency
 * metrics, and pixel-equivalence verification results.
 */
public class BenchmarkResult {

    public enum BenchmarkOperation {
        GRAYSCALE("Grayscale", DistributedProtocol.OP_GRAYSCALE, 0),
        BRIGHTNESS("Brightness (+25)", DistributedProtocol.OP_BRIGHTNESS, 25),
        BOX_BLUR("Box Blur (3x3)", DistributedProtocol.OP_BOX_BLUR, 0),
        SOBEL_EDGE("Sobel Edge Detection", DistributedProtocol.OP_SOBEL_EDGE, 0);

        private final String displayName;
        private final int protocolOp;
        private final int brightnessDelta;

        BenchmarkOperation(String displayName, int protocolOp, int brightnessDelta) {
            this.displayName = displayName;
            this.protocolOp = protocolOp;
            this.brightnessDelta = brightnessDelta;
        }

        public String getDisplayName() {
            return displayName;
        }

        public int getProtocolOp() {
            return protocolOp;
        }

        public int getBrightnessDelta() {
            return brightnessDelta;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public enum BenchmarkMode {
        SEQUENTIAL("Sequential", 1),
        PARALLEL_2("Parallel (2T)", 2),
        PARALLEL_4("Parallel (4T)", 4),
        PARALLEL_8("Parallel (8T)", 8),
        DISTRIBUTED_2("Distributed (2W)", 2);

        private final String displayName;
        private final int workerCount;

        BenchmarkMode(String displayName, int workerCount) {
            this.displayName = displayName;
            this.workerCount = workerCount;
        }

        public String getDisplayName() {
            return displayName;
        }

        public int getWorkerCount() {
            return workerCount;
        }
    }

    public static class ModeMetrics {
        public final boolean available;
        public final int trials;
        public final double avgMs;
        public final double minMs;
        public final double maxMs;
        public final double speedup;
        public final double efficiencyPct;
        public final long mismatchCount;
        public final double mse;
        public final int maxChannelDiff;
        public final double matchingPixelPct;
        public final String validationStatus;

        private ModeMetrics(boolean available, int trials, double avgMs, double minMs, double maxMs,
                            double speedup, double efficiencyPct, long mismatchCount,
                            double mse, int maxChannelDiff, double matchingPixelPct, String validationStatus) {
            this.available = available;
            this.trials = trials;
            this.avgMs = avgMs;
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.speedup = speedup;
            this.efficiencyPct = efficiencyPct;
            this.mismatchCount = mismatchCount;
            this.mse = mse;
            this.maxChannelDiff = maxChannelDiff;
            this.matchingPixelPct = matchingPixelPct;
            this.validationStatus = validationStatus;
        }

        public static ModeMetrics of(int trials, double avgMs, double minMs, double maxMs,
                                     double speedup, double efficiencyPct,
                                     ImageValidator.ValidationResult validation) {
            return new ModeMetrics(true, trials, avgMs, minMs, maxMs,
                    speedup, efficiencyPct, validation.mismatchCount,
                    validation.mse, validation.maxChannelDiff,
                    validation.matchingPixelPct, validation.status);
        }

        public static ModeMetrics unavailable() {
            return new ModeMetrics(false, 0, 0, 0, 0, 0, 0, 0, 0.0, 0, 0.0, "N/A");
        }
    }

    public static class BenchmarkSuiteResult {
        public final int imageWidth;
        public final int imageHeight;
        public final int trialsPerMode;
        public final Map<BenchmarkOperation, Map<BenchmarkMode, ModeMetrics>> data;
        public final boolean distributedAvailable;
        public final String distributedWarning;
        public final long totalMismatches;

        public BenchmarkSuiteResult(int imageWidth, int imageHeight, int trialsPerMode,
                                    Map<BenchmarkOperation, Map<BenchmarkMode, ModeMetrics>> data,
                                    boolean distributedAvailable, String distributedWarning,
                                    long totalMismatches) {
            this.imageWidth = imageWidth;
            this.imageHeight = imageHeight;
            this.trialsPerMode = trialsPerMode;
            this.data = data;
            this.distributedAvailable = distributedAvailable;
            this.distributedWarning = distributedWarning;
            this.totalMismatches = totalMismatches;
        }

        public ModeMetrics getMetrics(BenchmarkOperation op, BenchmarkMode mode) {
            Map<BenchmarkMode, ModeMetrics> row = data.get(op);
            return row == null ? ModeMetrics.unavailable() : row.getOrDefault(mode, ModeMetrics.unavailable());
        }

        public String getBestModeName(BenchmarkOperation op) {
            Map<BenchmarkMode, ModeMetrics> row = data.get(op);
            if (row == null) {
                return "N/A";
            }
            BenchmarkMode bestMode = null;
            double bestAvg = Double.MAX_VALUE;
            for (BenchmarkMode mode : BenchmarkMode.values()) {
                ModeMetrics m = row.get(mode);
                if (m != null && m.available && m.avgMs < bestAvg) {
                    bestAvg = m.avgMs;
                    bestMode = mode;
                }
            }
            return bestMode == null ? "N/A" : bestMode.getDisplayName();
        }
    }

    public static Map<BenchmarkOperation, Map<BenchmarkMode, ModeMetrics>> createEmptyDataMap() {
        Map<BenchmarkOperation, Map<BenchmarkMode, ModeMetrics>> map = new EnumMap<>(BenchmarkOperation.class);
        for (BenchmarkOperation op : BenchmarkOperation.values()) {
            map.put(op, new EnumMap<>(BenchmarkMode.class));
        }
        return map;
    }
}
