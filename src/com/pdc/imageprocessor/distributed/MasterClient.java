package com.pdc.imageprocessor.distributed;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates Phase 4, 6B & 6C distributed image processing across two local
 * WorkerServer processes (localhost:5001 and localhost:5002).
 *
 * Phase 6C adds:
 * - Configurable STATIC (50/50) vs DYNAMIC (weighted by worker throughput) splitting
 * - Per-worker execution time & row-count telemetry in DistributedResult
 */
public class MasterClient {

    public enum LoadBalanceMode {
        STATIC("Static (50/50)"),
        DYNAMIC("Dynamic (Weighted)");

        private final String displayName;

        LoadBalanceMode(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public static final String DEFAULT_HOST = "localhost";
    public static final int WORKER_1_PORT = 5001;
    public static final int WORKER_2_PORT = 5002;
    public static final int DEFAULT_MAX_RETRIES = 2;

    private static final int PROBE_TIMEOUT_MS = 500;
    private static final int CONNECT_TIMEOUT_MS = 2000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static final AtomicLong JOB_ID_GENERATOR = new AtomicLong(1);
    private static final Map<String, Double> WORKER_MS_PER_KPIXEL = new ConcurrentHashMap<>();

    public static class WorkerHealth {
        public final String host;
        public final int port;
        public final boolean online;
        public final double latencyMs;
        public final long lastCheckedMillis;

        public WorkerHealth(String host, int port, boolean online, double latencyMs, long lastCheckedMillis) {
            this.host = host;
            this.port = port;
            this.online = online;
            this.latencyMs = latencyMs;
            this.lastCheckedMillis = lastCheckedMillis;
        }

        public String toStatusString() {
            return online ? String.format("Online (%.1f ms)", latencyMs) : "Offline";
        }
    }

    public static class DistributedResult {
        public final BufferedImage image;
        public final double elapsedMs;
        public final boolean recovered;
        public final List<String> eventLog;
        public final LoadBalanceMode loadBalanceMode;
        public final int worker1Rows;
        public final int worker2Rows;
        public final double worker1TimeMs;
        public final double worker2TimeMs;

        public DistributedResult(BufferedImage image, double elapsedMs, boolean recovered, List<String> eventLog) {
            this(image, elapsedMs, recovered, eventLog, LoadBalanceMode.STATIC, 0, 0, 0.0, 0.0);
        }

        public DistributedResult(BufferedImage image, double elapsedMs, boolean recovered, List<String> eventLog,
                                 LoadBalanceMode loadBalanceMode, int worker1Rows, int worker2Rows,
                                 double worker1TimeMs, double worker2TimeMs) {
            this.image = image;
            this.elapsedMs = elapsedMs;
            this.recovered = recovered;
            this.eventLog = eventLog;
            this.loadBalanceMode = loadBalanceMode;
            this.worker1Rows = worker1Rows;
            this.worker2Rows = worker2Rows;
            this.worker1TimeMs = worker1TimeMs;
            this.worker2TimeMs = worker2TimeMs;
        }
    }

    public static void resetPerformanceHistory() {
        WORKER_MS_PER_KPIXEL.clear();
    }

    /**
     * Records observed worker throughput (ms per 1,000 pixels) using an exponential
     * moving average so subsequent DYNAMIC jobs weight faster workers higher.
     */
    public static void recordWorkerSample(String host, int port, long pixelCount, double elapsedMs) {
        if (pixelCount <= 0 || elapsedMs <= 0.0) {
            return;
        }
        String key = host + ":" + port;
        double sample = (elapsedMs * 1000.0) / pixelCount;
        WORKER_MS_PER_KPIXEL.merge(key, sample, (oldVal, newVal) -> 0.5 * oldVal + 0.5 * newVal);
    }

    /**
     * Performs a lightweight heartbeat ping (OP_PING) to measure worker
     * availability and round-trip latency.
     */
    public static WorkerHealth checkWorkerHealth(String host, int port) {
        long checkedAt = System.currentTimeMillis();
        long startNanos = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MS);
            socket.setSoTimeout(PROBE_TIMEOUT_MS);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            out.writeLong(-1L);
            out.writeInt(DistributedProtocol.OP_PING);
            out.flush();

            int ack = in.readInt();
            if (ack == DistributedProtocol.PING_ACK) {
                double latencyMs = (System.nanoTime() - startNanos) / 1_000_000.0;
                return new WorkerHealth(host, port, true, latencyMs, checkedAt);
            }
            return new WorkerHealth(host, port, false, -1.0, checkedAt);
        } catch (IOException e) {
            return new WorkerHealth(host, port, false, -1.0, checkedAt);
        }
    }

    /**
     * Checks whether a WorkerServer is reachable and responding to heartbeat pings.
     */
    public static boolean isWorkerOnline(String host, int port) {
        return checkWorkerHealth(host, port).online;
    }

    /**
     * Splits the image into two horizontal strips, sends them concurrently to
     * Worker 1 (localhost:5001) and Worker 2 (localhost:5002), automatically
     * reassigns failed strips to the surviving worker, and stitches the result.
     */
    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta)
            throws IOException {
        return processDistributed(source, operation, brightnessDelta,
                DEFAULT_HOST, WORKER_1_PORT, DEFAULT_HOST, WORKER_2_PORT,
                DEFAULT_MAX_RETRIES, LoadBalanceMode.STATIC);
    }

    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta,
                                                       LoadBalanceMode mode) throws IOException {
        return processDistributed(source, operation, brightnessDelta,
                DEFAULT_HOST, WORKER_1_PORT, DEFAULT_HOST, WORKER_2_PORT,
                DEFAULT_MAX_RETRIES, mode);
    }

    /**
     * Overload allowing custom host/port pairs (uses DEFAULT_MAX_RETRIES and STATIC mode).
     */
    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta,
                                                       String host1, int port1, String host2, int port2)
            throws IOException {
        return processDistributed(source, operation, brightnessDelta,
                host1, port1, host2, port2, DEFAULT_MAX_RETRIES, LoadBalanceMode.STATIC);
    }

    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta,
                                                       String host1, int port1, String host2, int port2,
                                                       int maxRetries) throws IOException {
        return processDistributed(source, operation, brightnessDelta,
                host1, port1, host2, port2, maxRetries, LoadBalanceMode.STATIC);
    }

    /**
     * Full overload supporting custom endpoints, retry limit, and STATIC/DYNAMIC load balancing.
     */
    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta,
                                                       String host1, int port1, String host2, int port2,
                                                       int maxRetries, LoadBalanceMode mode) throws IOException {
        long totalStartNanos = System.nanoTime();

        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] dstPixels = new int[width * height];

        long jobId = JOB_ID_GENERATOR.getAndIncrement();
        boolean needsHalo = (operation == DistributedProtocol.OP_BOX_BLUR
                || operation == DistributedProtocol.OP_SOBEL_EDGE);

        List<String> eventLog = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean recoveredFlag = new AtomicBoolean(false);

        int midY = computeSplitRow(height, mode, host1, port1, host2, port2);
        int w1Rows = midY;
        int w2Rows = height - midY;

        List<Callable<StripExecutionResult>> tasks = new ArrayList<>(2);

        if (w1Rows > 0) {
            DistributedProtocol.TileRequest req1 = buildTileRequest(
                    jobId, operation, brightnessDelta, srcPixels, width, height, 0, midY, needsHalo);
            eventLog.add(String.format("Job #%d [%s]: Strip [0, %d) (%d rows) -> %s:%d",
                    jobId, mode.name(), midY, w1Rows, host1, port1));
            tasks.add(() -> executeStrip(1, req1, host1, port1, host2, port2, maxRetries, eventLog, recoveredFlag));
        }

        if (w2Rows > 0) {
            DistributedProtocol.TileRequest req2 = buildTileRequest(
                    jobId, operation, brightnessDelta, srcPixels, width, height, midY, height, needsHalo);
            eventLog.add(String.format("Job #%d [%s]: Strip [%d, %d) (%d rows) -> %s:%d",
                    jobId, mode.name(), midY, height, w2Rows, host2, port2));
            tasks.add(() -> executeStrip(2, req2, host2, port2, host1, port1, maxRetries, eventLog, recoveredFlag));
        }

        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        boolean[] rowsCovered = new boolean[height];
        double w1TimeMs = 0.0;
        double w2TimeMs = 0.0;

        try {
            List<Future<StripExecutionResult>> futures = executor.invokeAll(tasks);
            for (Future<StripExecutionResult> future : futures) {
                StripExecutionResult stripRes = future.get();
                DistributedProtocol.TileResponse res = stripRes.response;

                if (res.jobId != jobId) {
                    throw new IOException("Mismatched jobId in worker response.");
                }
                int stripRows = res.endY - res.startY;
                int expectedCount = width * stripRows;
                if (res.outWidth != width || res.processedCorePixels.length != expectedCount) {
                    throw new IOException("Invalid response dimensions from worker.");
                }

                for (int y = res.startY; y < res.endY; y++) {
                    if (rowsCovered[y]) {
                        throw new IOException("Duplicate row detected during stitching at y=" + y);
                    }
                    rowsCovered[y] = true;
                }

                System.arraycopy(res.processedCorePixels, 0, dstPixels, res.startY * width, expectedCount);

                if (stripRes.workerSlot == 1) {
                    w1TimeMs = stripRes.elapsedMs;
                } else {
                    w2TimeMs = stripRes.elapsedMs;
                }

                // Update throughput history for the worker that actually executed the strip
                recordWorkerSample(stripRes.executedHost, stripRes.executedPort,
                        (long) width * stripRows, stripRes.elapsedMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Distributed processing interrupted.", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException("Worker execution failed: " + cause.getMessage(), cause);
        } finally {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        for (int y = 0; y < height; y++) {
            if (!rowsCovered[y]) {
                throw new IOException("Missing row detected during stitching at y=" + y);
            }
        }

        BufferedImage resultImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        resultImage.setRGB(0, 0, width, height, dstPixels, 0, width);

        double elapsedMs = (System.nanoTime() - totalStartNanos) / 1_000_000.0;
        return new DistributedResult(resultImage, elapsedMs, recoveredFlag.get(),
                new ArrayList<>(eventLog), mode, w1Rows, w2Rows, w1TimeMs, w2TimeMs);
    }

    private static int computeSplitRow(int height, LoadBalanceMode mode,
                                       String host1, int port1, String host2, int port2) {
        if (height <= 1 || mode == LoadBalanceMode.STATIC) {
            return height / 2;
        }

        Double rate1 = WORKER_MS_PER_KPIXEL.get(host1 + ":" + port1);
        Double rate2 = WORKER_MS_PER_KPIXEL.get(host2 + ":" + port2);

        double ratio1 = 0.5;
        if (rate1 != null && rate2 != null && rate1 > 0.0 && rate2 > 0.0) {
            double speed1 = 1.0 / rate1;
            double speed2 = 1.0 / rate2;
            ratio1 = speed1 / (speed1 + speed2);
        }

        // Clamp split ratio to [0.20, 0.80] so both workers stay active on weighted splits
        ratio1 = Math.max(0.20, Math.min(0.80, ratio1));
        int split = (int) Math.round(height * ratio1);
        return Math.max(1, Math.min(height - 1, split));
    }

    private static class StripExecutionResult {
        final int workerSlot;
        final DistributedProtocol.TileResponse response;
        final double elapsedMs;
        final String executedHost;
        final int executedPort;

        StripExecutionResult(int workerSlot, DistributedProtocol.TileResponse response,
                             double elapsedMs, String executedHost, int executedPort) {
            this.workerSlot = workerSlot;
            this.response = response;
            this.elapsedMs = elapsedMs;
            this.executedHost = executedHost;
            this.executedPort = executedPort;
        }
    }

    private static StripExecutionResult executeStrip(
            int workerSlot,
            DistributedProtocol.TileRequest request,
            String primaryHost, int primaryPort,
            String backupHost, int backupPort,
            int maxRetries,
            List<String> eventLog,
            AtomicBoolean recoveredFlag) throws IOException {
        long startNanos = System.nanoTime();
        try {
            DistributedProtocol.TileResponse response = sendToWorker(primaryHost, primaryPort, request);
            double elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0;
            return new StripExecutionResult(workerSlot, response, elapsedMs, primaryHost, primaryPort);
        } catch (IOException primaryError) {
            eventLog.add(String.format(
                    "Job #%d: Primary %s:%d failed on strip [%d, %d) (%s). Reassigning to %s:%d...",
                    request.jobId, primaryHost, primaryPort, request.startY, request.endY,
                    primaryError.getMessage(), backupHost, backupPort));

            IOException lastError = primaryError;
            int attempts = Math.max(1, maxRetries);
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    long retryStart = System.nanoTime();
                    DistributedProtocol.TileResponse backupResponse = sendToWorker(backupHost, backupPort, request);
                    double retryMs = (System.nanoTime() - retryStart) / 1_000_000.0;
                    if (backupResponse.jobId == request.jobId
                            && backupResponse.startY == request.startY
                            && backupResponse.endY == request.endY) {
                        recoveredFlag.set(true);
                        eventLog.add(String.format(
                                "Job #%d: Recovered strip [%d, %d) on %s:%d (retry %d/%d).",
                                request.jobId, request.startY, request.endY,
                                backupHost, backupPort, attempt, attempts));
                        return new StripExecutionResult(workerSlot, backupResponse, retryMs, backupHost, backupPort);
                    }
                    lastError = new IOException("Backup worker returned mismatched strip metadata.");
                } catch (IOException retryError) {
                    lastError = retryError;
                    eventLog.add(String.format(
                            "Job #%d: Retry %d/%d on %s:%d failed (%s).",
                            request.jobId, attempt, attempts, backupHost, backupPort, retryError.getMessage()));
                }
            }

            throw new IOException(String.format(
                    "Strip [%d, %d) failed on %s:%d and could not be recovered on %s:%d after %d retries: %s",
                    request.startY, request.endY, primaryHost, primaryPort,
                    backupHost, backupPort, attempts, lastError.getMessage()), lastError);
        }
    }

    private static DistributedProtocol.TileRequest buildTileRequest(
            long jobId, int operation, int brightnessDelta,
            int[] srcPixels, int fullWidth, int fullHeight,
            int startY, int endY, boolean needsHalo) {

        int haloTop = (needsHalo && startY > 0) ? 1 : 0;
        int haloBottom = (needsHalo && endY < fullHeight) ? 1 : 0;

        int copyStartY = startY - haloTop;
        int copyEndY = endY + haloBottom;
        int tileHeight = copyEndY - copyStartY;

        int[] tilePixels = new int[fullWidth * tileHeight];
        System.arraycopy(srcPixels, copyStartY * fullWidth, tilePixels, 0, tilePixels.length);

        return new DistributedProtocol.TileRequest(
                jobId, operation, brightnessDelta,
                fullWidth, fullHeight, startY, endY,
                haloTop, haloBottom, fullWidth, tileHeight, tilePixels
        );
    }

    private static DistributedProtocol.TileResponse sendToWorker(
            String host, int port, DistributedProtocol.TileRequest request) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            DistributedProtocol.writeRequest(out, request);
            return DistributedProtocol.readResponse(in);
        } catch (IOException e) {
            throw new IOException("Worker at " + host + ":" + port + " unreachable/failed (" + e.getMessage() + ")", e);
        }
    }
}
