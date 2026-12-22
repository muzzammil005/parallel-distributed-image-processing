package com.pdc.imageprocessor.benchmark;

import java.awt.image.BufferedImage;

/**
 * Phase 6A: Correctness validation utility comparing two BufferedImages of
 * equal dimensions and computing MSE, max channel difference, matching pixel
 * percentage, and PASS/MISMATCH status.
 */
public final class ImageValidator {

    private ImageValidator() {
    }

    public static class ValidationResult {
        public final boolean comparable;
        public final double mse;
        public final int maxChannelDiff;
        public final long totalPixels;
        public final long matchingPixels;
        public final long mismatchCount;
        public final double matchingPixelPct;
        public final String status;

        private ValidationResult(boolean comparable, double mse, int maxChannelDiff,
                                 long totalPixels, long matchingPixels, long mismatchCount,
                                 double matchingPixelPct, String status) {
            this.comparable = comparable;
            this.mse = mse;
            this.maxChannelDiff = maxChannelDiff;
            this.totalPixels = totalPixels;
            this.matchingPixels = matchingPixels;
            this.mismatchCount = mismatchCount;
            this.matchingPixelPct = matchingPixelPct;
            this.status = status;
        }

        public static ValidationResult selfPass(BufferedImage img) {
            long total = img == null ? 0 : (long) img.getWidth() * img.getHeight();
            return new ValidationResult(true, 0.0, 0, total, total, 0, 100.0, "PASS");
        }

        public static ValidationResult notComparable() {
            return new ValidationResult(false, 0.0, 0, 0, 0, -1, 0.0, "MISMATCH");
        }
    }

    /**
     * Compares an actual output image against the expected (sequential) reference image.
     *
     * @param expected Reference BufferedImage (e.g., Sequential output).
     * @param actual   Candidate BufferedImage (e.g., Parallel or Distributed output).
     * @return ValidationResult with MSE, max channel diff, matching %, and PASS/MISMATCH.
     */
    public static ValidationResult compare(BufferedImage expected, BufferedImage actual) {
        if (expected == null || actual == null) {
            return ValidationResult.notComparable();
        }
        int width = expected.getWidth();
        int height = expected.getHeight();
        if (width != actual.getWidth() || height != actual.getHeight() || width <= 0 || height <= 0) {
            return ValidationResult.notComparable();
        }

        int[] expPixels = expected.getRGB(0, 0, width, height, null, 0, width);
        int[] actPixels = actual.getRGB(0, 0, width, height, null, 0, width);

        long totalPixels = (long) width * height;
        long matchingPixels = 0;
        double sumSquaredError = 0.0;
        int maxChannelDiff = 0;

        for (int i = 0; i < expPixels.length; i++) {
            int e = expPixels[i];
            int a = actPixels[i];

            if (e == a) {
                matchingPixels++;
                continue;
            }

            int da = Math.abs(((e >> 24) & 0xFF) - ((a >> 24) & 0xFF));
            int dr = Math.abs(((e >> 16) & 0xFF) - ((a >> 16) & 0xFF));
            int dg = Math.abs(((e >> 8) & 0xFF) - ((a >> 8) & 0xFF));
            int db = Math.abs((e & 0xFF) - (a & 0xFF));

            maxChannelDiff = Math.max(maxChannelDiff, Math.max(Math.max(da, dr), Math.max(dg, db)));
            sumSquaredError += (double) dr * dr + (double) dg * dg + (double) db * db;
        }

        long mismatchCount = totalPixels - matchingPixels;
        double mse = sumSquaredError / (3.0 * totalPixels);
        double matchingPct = (matchingPixels * 100.0) / totalPixels;
        String status = (mismatchCount == 0) ? "PASS" : "MISMATCH";

        return new ValidationResult(true, mse, maxChannelDiff, totalPixels,
                matchingPixels, mismatchCount, matchingPct, status);
    }
}
