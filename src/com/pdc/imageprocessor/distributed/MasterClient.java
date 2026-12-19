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
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates Phase 4 distributed image processing across two local WorkerServer
 * processes (localhost:5001 and localhost:5002).
 * Splits the image into two horizontal halves, dispatches them concurrently
 * over TCP sockets using the binary protocol, and stitches the returned core
 * rows back into the final BufferedImage.
 */
public class MasterClient {

    public static final String DEFAULT_HOST = "localhost";
    public static final int WORKER_1_PORT = 5001;
    public static final int WORKER_2_PORT = 5002;

    private static final int PROBE_TIMEOUT_MS = 500;
    private static final int CONNECT_TIMEOUT_MS = 2000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static final AtomicLong JOB_ID_GENERATOR = new AtomicLong(1);

    public static class DistributedResult {
        public final BufferedImage image;
        public final double elapsedMs;

        public DistributedResult(BufferedImage image, double elapsedMs) {
            this.image = image;
            this.elapsedMs = elapsedMs;
        }
    }

    /**
     * Checks whether a WorkerServer is reachable at the given host and port.
     */
    public static boolean isWorkerOnline(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MS);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Splits the image into two horizontal strips, sends them concurrently to
     * Worker 1 (localhost:5001) and Worker 2 (localhost:5002), and stitches the
     * processed core rows into a new BufferedImage.
     */
    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta)
            throws IOException {
        return processDistributed(source, operation, brightnessDelta,
                DEFAULT_HOST, WORKER_1_PORT, DEFAULT_HOST, WORKER_2_PORT);
    }

    /**
     * Overload allowing custom host/port pairs (useful for testing).
     */
    public static DistributedResult processDistributed(BufferedImage source, int operation, int brightnessDelta,
                                                       String host1, int port1, String host2, int port2)
            throws IOException {
        long totalStartNanos = System.nanoTime();

        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] dstPixels = new int[width * height];

        long jobId = JOB_ID_GENERATOR.getAndIncrement();
        boolean needsHalo = (operation == DistributedProtocol.OP_BOX_BLUR
                || operation == DistributedProtocol.OP_SOBEL_EDGE);

        int midY = height / 2;
        List<Callable<DistributedProtocol.TileResponse>> tasks = new ArrayList<>(2);

        if (midY > 0) {
            DistributedProtocol.TileRequest req1 = buildTileRequest(
                    jobId, operation, brightnessDelta, srcPixels, width, height, 0, midY, needsHalo);
            tasks.add(() -> sendToWorker(host1, port1, req1));
        }

        if (height - midY > 0) {
            DistributedProtocol.TileRequest req2 = buildTileRequest(
                    jobId, operation, brightnessDelta, srcPixels, width, height, midY, height, needsHalo);
            tasks.add(() -> sendToWorker(host2, port2, req2));
        }

        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<DistributedProtocol.TileResponse>> futures = executor.invokeAll(tasks);
            for (Future<DistributedProtocol.TileResponse> future : futures) {
                DistributedProtocol.TileResponse res = future.get();
                if (res.jobId != jobId) {
                    throw new IOException("Mismatched jobId in worker response.");
                }
                int expectedCount = width * (res.endY - res.startY);
                if (res.outWidth != width || res.processedCorePixels.length != expectedCount) {
                    throw new IOException("Invalid response dimensions from worker.");
                }
                System.arraycopy(res.processedCorePixels, 0, dstPixels, res.startY * width, expectedCount);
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

        BufferedImage resultImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        resultImage.setRGB(0, 0, width, height, dstPixels, 0, width);

        double elapsedMs = (System.nanoTime() - totalStartNanos) / 1_000_000.0;
        return new DistributedResult(resultImage, elapsedMs);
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
            throw new IOException("Worker at " + host + ":" + port + " is unreachable or failed (" + e.getMessage() + ")", e);
        }
    }
}
