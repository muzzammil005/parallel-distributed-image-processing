package com.pdc.imageprocessor;

import java.awt.image.BufferedImage;

/**
 * Contains sequential (single-threaded) image processing algorithms for Phase 1 & Phase 2.
 * Each method takes a BufferedImage and returns a new processed BufferedImage
 * without modifying the input image.
 */
public class ImageProcessor {

    /**
     * Converts the given image to grayscale using the standard luminance formula:
     * gray = 0.299 * R + 0.587 * G + 0.114 * B
     *
     * @param source The input image to convert.
     * @return A new grayscale BufferedImage.
     */
    public static BufferedImage toGrayscale(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = source.getRGB(x, y);

                int alpha = (argb >> 24) & 0xFF;
                int red = (argb >> 16) & 0xFF;
                int green = (argb >> 8) & 0xFF;
                int blue = argb & 0xFF;

                int gray = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));

                int newPixel = (alpha << 24) | (gray << 16) | (gray << 8) | gray;
                result.setRGB(x, y, newPixel);
            }
        }

        return result;
    }

    /**
     * Adjusts the brightness of the given image by adding a constant delta
     * to each RGB color channel.
     *
     * @param source The input image.
     * @param delta  Positive values brighten the image; negative values darken it.
     * @return A new brightness-adjusted BufferedImage.
     */
    public static BufferedImage adjustBrightness(BufferedImage source, int delta) {
        int width = source.getWidth();
        int height = source.getHeight();

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = source.getRGB(x, y);

                int alpha = (argb >> 24) & 0xFF;
                int red = clamp(((argb >> 16) & 0xFF) + delta);
                int green = clamp(((argb >> 8) & 0xFF) + delta);
                int blue = clamp((argb & 0xFF) + delta);

                int newPixel = (alpha << 24) | (red << 16) | (green << 8) | blue;
                result.setRGB(x, y, newPixel);
            }
        }

        return result;
    }

    /**
     * Applies a 3x3 Box Blur filter by averaging the RGB values of each pixel's
     * 3x3 neighborhood. Image borders are handled safely by clamping neighbor
     * coordinates to the image bounds.
     *
     * @param source The input image.
     * @return A new blurred BufferedImage.
     */
    public static BufferedImage boxBlur(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sumRed = 0;
                int sumGreen = 0;
                int sumBlue = 0;

                for (int dy = -1; dy <= 1; dy++) {
                    int ny = clampIndex(y + dy, 0, height - 1);
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = clampIndex(x + dx, 0, width - 1);
                        int neighborRgb = source.getRGB(nx, ny);
                        sumRed += (neighborRgb >> 16) & 0xFF;
                        sumGreen += (neighborRgb >> 8) & 0xFF;
                        sumBlue += neighborRgb & 0xFF;
                    }
                }

                int alpha = (source.getRGB(x, y) >> 24) & 0xFF;
                int avgRed = clamp((int) Math.round(sumRed / 9.0));
                int avgGreen = clamp((int) Math.round(sumGreen / 9.0));
                int avgBlue = clamp((int) Math.round(sumBlue / 9.0));

                int newPixel = (alpha << 24) | (avgRed << 16) | (avgGreen << 8) | avgBlue;
                result.setRGB(x, y, newPixel);
            }
        }

        return result;
    }

    /**
     * Applies Sobel Edge Detection to the given image.
     * Converts the input to a temporary grayscale luminance buffer first so the
     * source image is never mutated, then computes horizontal (Gx) and vertical (Gy)
     * Sobel gradients with clamped border coordinates.
     *
     * @param source The input image.
     * @return A new grayscale edge-magnitude BufferedImage.
     */
    public static BufferedImage sobelEdgeDetection(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();

        // Temporary working buffer keeps the source image completely untouched
        int[][] luminance = toLuminanceBuffer(source);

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

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int gx = 0;
                int gy = 0;

                for (int ky = -1; ky <= 1; ky++) {
                    int ny = clampIndex(y + ky, 0, height - 1);
                    for (int kx = -1; kx <= 1; kx++) {
                        int nx = clampIndex(x + kx, 0, width - 1);
                        int gray = luminance[ny][nx];
                        gx += gray * kernelX[ky + 1][kx + 1];
                        gy += gray * kernelY[ky + 1][kx + 1];
                    }
                }

                int magnitude = clamp((int) Math.round(Math.hypot(gx, gy)));
                int alpha = (source.getRGB(x, y) >> 24) & 0xFF;

                int newPixel = (alpha << 24) | (magnitude << 16) | (magnitude << 8) | magnitude;
                result.setRGB(x, y, newPixel);
            }
        }

        return result;
    }

    /**
     * Builds a temporary 2D grayscale luminance buffer from the source image
     * without modifying the source image.
     */
    private static int[][] toLuminanceBuffer(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[][] buffer = new int[height][width];

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = source.getRGB(x, y);
                int red = (argb >> 16) & 0xFF;
                int green = (argb >> 8) & 0xFF;
                int blue = argb & 0xFF;
                buffer[y][x] = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));
            }
        }

        return buffer;
    }

    /**
     * Creates an independent copy of a BufferedImage so the original image
     * remains untouched when filters are applied or reset.
     *
     * @param source The image to copy.
     * @return A new BufferedImage with identical pixel data.
     */
    public static BufferedImage copyImage(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();

        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                copy.setRGB(x, y, source.getRGB(x, y));
            }
        }
        return copy;
    }

    /**
     * Clamps a color channel value to the valid 8-bit range [0, 255].
     */
    private static int clamp(int value) {
        return clampIndex(value, 0, 255);
    }

    /**
     * Clamps an integer value to the inclusive range [min, max].
     */
    private static int clampIndex(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
