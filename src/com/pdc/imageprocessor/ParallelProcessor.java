package com.pdc.imageprocessor;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Provides parallel (multithreaded) implementations of the image processing
 * algorithms using a fixed-size thread pool (ExecutorService).
 *
 * The image is partitioned into horizontal strips with disjoint output write
 * regions so threads never write to the same pixel, preventing race conditions.
 * Neighborhood filters (Box Blur and Sobel) read a 1-pixel halo above and below
 * each strip, clamped safely at image boundaries.
 */
public class ParallelProcessor {

    @FunctionalInterface
    private interface StripTask {
        void processStrip(int startY, int endY);
    }

    /**
     * Converts the given image to grayscale in parallel using horizontal strips.
     *
     * @param source  The input image (never mutated).
     * @param threads Number of worker threads to use.
     * @return A new grayscale BufferedImage.
     */
    public static BufferedImage toGrayscale(BufferedImage source, int threads) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] dstPixels = new int[width * height];

        runStrips(height, threads, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    int argb = srcPixels[rowOffset + x];
                    int alpha = (argb >> 24) & 0xFF;
                    int red = (argb >> 16) & 0xFF;
                    int green = (argb >> 8) & 0xFF;
                    int blue = argb & 0xFF;

                    int gray = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));
                    dstPixels[rowOffset + x] = (alpha << 24) | (gray << 16) | (gray << 8) | gray;
                }
            }
        });

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, width, height, dstPixels, 0, width);
        return result;
    }

    /**
     * Adjusts image brightness in parallel using horizontal strips.
     *
     * @param source  The input image (never mutated).
     * @param delta   Brightness offset (positive brightens, negative darkens).
     * @param threads Number of worker threads to use.
     * @return A new brightness-adjusted BufferedImage.
     */
    public static BufferedImage adjustBrightness(BufferedImage source, int delta, int threads) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] dstPixels = new int[width * height];

        runStrips(height, threads, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    int argb = srcPixels[rowOffset + x];
                    int alpha = (argb >> 24) & 0xFF;
                    int red = clamp(((argb >> 16) & 0xFF) + delta);
                    int green = clamp(((argb >> 8) & 0xFF) + delta);
                    int blue = clamp((argb & 0xFF) + delta);

                    dstPixels[rowOffset + x] = (alpha << 24) | (red << 16) | (green << 8) | blue;
                }
            }
        });

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, width, height, dstPixels, 0, width);
        return result;
    }

    /**
     * Applies a 3x3 Box Blur in parallel. Each thread writes only to its disjoint
     * strip [startY, endY) while reading a 1-pixel halo above (startY - 1) and
     * below (endY) from the read-only source buffer, clamped at image borders.
     *
     * @param source  The input image (never mutated).
     * @param threads Number of worker threads to use.
     * @return A new blurred BufferedImage.
     */
    public static BufferedImage boxBlur(BufferedImage source, int threads) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] dstPixels = new int[width * height];

        runStrips(height, threads, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    int sumRed = 0;
                    int sumGreen = 0;
                    int sumBlue = 0;

                    for (int dy = -1; dy <= 1; dy++) {
                        int ny = clampIndex(y + dy, 0, height - 1);
                        int neighborRow = ny * width;
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = clampIndex(x + dx, 0, width - 1);
                            int neighborRgb = srcPixels[neighborRow + nx];
                            sumRed += (neighborRgb >> 16) & 0xFF;
                            sumGreen += (neighborRgb >> 8) & 0xFF;
                            sumBlue += neighborRgb & 0xFF;
                        }
                    }

                    int alpha = (srcPixels[rowOffset + x] >> 24) & 0xFF;
                    int avgRed = clamp((int) Math.round(sumRed / 9.0));
                    int avgGreen = clamp((int) Math.round(sumGreen / 9.0));
                    int avgBlue = clamp((int) Math.round(sumBlue / 9.0));

                    dstPixels[rowOffset + x] = (alpha << 24) | (avgRed << 16) | (avgGreen << 8) | avgBlue;
                }
            }
        });

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, width, height, dstPixels, 0, width);
        return result;
    }

    /**
     * Applies Sobel Edge Detection in parallel.
     * Pass 1 computes a temporary grayscale luminance buffer in parallel (keeping
     * the source image untouched). Pass 2 computes Gx and Gy gradients per strip
     * using a 1-pixel halo above and below each strip, clamped at image borders.
     *
     * @param source  The input image (never mutated).
     * @param threads Number of worker threads to use.
     * @return A new grayscale edge-magnitude BufferedImage.
     */
    public static BufferedImage sobelEdgeDetection(BufferedImage source, int threads) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] srcPixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] luminance = new int[width * height];
        int[] dstPixels = new int[width * height];

        // Pass 1: Build temporary luminance buffer across disjoint horizontal strips
        runStrips(height, threads, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    int argb = srcPixels[rowOffset + x];
                    int red = (argb >> 16) & 0xFF;
                    int green = (argb >> 8) & 0xFF;
                    int blue = argb & 0xFF;
                    luminance[rowOffset + x] = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));
                }
            }
        });

        int[][] kernelX = {
                {-1, 0, 1},
                {-2, 0, 2},
                {-1, 0, 1}
        };
        int[][] kernelY = {
                {-1, -2, -1},
                {0, 0, 0},
                {1, 2, 1}
        };

        // Pass 2: Compute Sobel gradients with 1-pixel halo reads and disjoint writes
        runStrips(height, threads, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    int gx = 0;
                    int gy = 0;

                    for (int ky = -1; ky <= 1; ky++) {
                        int ny = clampIndex(y + ky, 0, height - 1);
                        int neighborRow = ny * width;
                        for (int kx = -1; kx <= 1; kx++) {
                            int nx = clampIndex(x + kx, 0, width - 1);
                            int gray = luminance[neighborRow + nx];
                            gx += gray * kernelX[ky + 1][kx + 1];
                            gy += gray * kernelY[ky + 1][kx + 1];
                        }
                    }

                    int magnitude = clamp((int) Math.round(Math.hypot(gx, gy)));
                    int alpha = (srcPixels[rowOffset + x] >> 24) & 0xFF;
                    dstPixels[rowOffset + x] = (alpha << 24) | (magnitude << 16) | (magnitude << 8) | magnitude;
                }
            }
        });

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, width, height, dstPixels, 0, width);
        return result;
    }

    /**
     * Partitions [0, height) into horizontal strips, executes them on a fixed
     * thread pool, waits for all tasks to finish, and shuts down the pool cleanly.
     */
    private static void runStrips(int height, int threads, StripTask task) {
        if (threads < 1) {
            throw new IllegalArgumentException("Thread count must be at least 1.");
        }
        if (height <= 0) {
            return;
        }

        int stripCount = Math.min(threads, height);
        ExecutorService executor = Executors.newFixedThreadPool(stripCount);

        try {
            List<Callable<Void>> tasks = new ArrayList<>(stripCount);
            int baseRows = height / stripCount;
            int remainder = height % stripCount;

            int currentY = 0;
            for (int i = 0; i < stripCount; i++) {
                int rows = baseRows + (i < remainder ? 1 : 0);
                final int startY = currentY;
                final int endY = currentY + rows;
                currentY = endY;

                tasks.add(() -> {
                    task.processStrip(startY, endY);
                    return null;
                });
            }

            List<Future<Void>> futures = executor.invokeAll(tasks);
            for (Future<Void> future : futures) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Parallel processing was interrupted.", e);
        } catch (ExecutionException e) {
            throw new RuntimeException("Parallel processing failed.", e.getCause());
        } finally {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(60, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    private static int clamp(int value) {
        return clampIndex(value, 0, 255);
    }

    private static int clampIndex(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
