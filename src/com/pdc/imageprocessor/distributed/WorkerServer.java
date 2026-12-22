package com.pdc.imageprocessor.distributed;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Standalone TCP worker process for Phase 4 Distributed Image Processing.
 * Listens on a specified port (e.g., 5001 or 5002), receives an image strip
 * (with optional 1-pixel halo rows) over a binary DataInputStream, computes the
 * requested filter on the core rows, and returns ONLY the core rows.
 */
public class WorkerServer {

    public static void main(String[] args) {
        int port = 5001;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("Invalid port number: " + args[0]);
                System.err.println("Usage: java -cp bin com.pdc.imageprocessor.distributed.WorkerServer <port>");
                return;
            }
        }

        try (ServerSocket serverSocket = new ServerSocket()) {
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(port));

            // Clean shutdown when the process receives Ctrl+C / termination signal
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    if (!serverSocket.isClosed()) {
                        serverSocket.close();
                    }
                } catch (IOException ignored) {
                }
            }));

            System.out.println("WorkerServer listening on localhost:" + port);

            while (!serverSocket.isClosed()) {
                try (Socket client = serverSocket.accept()) {
                    handleClient(client);
                } catch (EOFException eof) {
                    // Normal when MasterClient performs a quick TCP connect/close health check
                } catch (IOException e) {
                    if (!serverSocket.isClosed()) {
                        System.err.println("[Port " + port + "] Connection error: " + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("Could not start WorkerServer on port " + port + ": " + e.getMessage());
        }
    }

    private static void handleClient(Socket client) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(client.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()));

        long jobId = in.readLong();
        int operation = in.readInt();

        if (operation == DistributedProtocol.OP_PING) {
            out.writeInt(DistributedProtocol.PING_ACK);
            out.flush();
            return;
        }

        DistributedProtocol.TileRequest req = DistributedProtocol.readRequestBody(in, jobId, operation);
        int coreHeight = req.endY - req.startY;
        int[] corePixels = processTile(req);

        DistributedProtocol.TileResponse res = new DistributedProtocol.TileResponse(
                req.jobId,
                req.startY,
                req.endY,
                req.tileWidth,
                coreHeight,
                corePixels
        );
        DistributedProtocol.writeResponse(out, res);
    }

    private static int[] processTile(DistributedProtocol.TileRequest req) {
        int width = req.tileWidth;
        int tileHeight = req.tileHeight;
        int coreHeight = req.endY - req.startY;
        int haloTop = req.haloTop;
        int[] src = req.pixels;
        int[] dst = new int[width * coreHeight];

        switch (req.operation) {
            case DistributedProtocol.OP_GRAYSCALE:
                processGrayscale(src, dst, width, haloTop, coreHeight);
                break;
            case DistributedProtocol.OP_BRIGHTNESS:
                processBrightness(src, dst, width, haloTop, coreHeight, req.brightnessDelta);
                break;
            case DistributedProtocol.OP_BOX_BLUR:
                processBoxBlur(src, dst, width, tileHeight, haloTop, coreHeight);
                break;
            case DistributedProtocol.OP_SOBEL_EDGE:
                processSobel(src, dst, width, tileHeight, haloTop, coreHeight);
                break;
            default:
                throw new IllegalArgumentException("Unsupported operation code: " + req.operation);
        }

        return dst;
    }

    private static void processGrayscale(int[] src, int[] dst, int width, int haloTop, int coreHeight) {
        for (int cy = 0; cy < coreHeight; cy++) {
            int ty = haloTop + cy;
            int srcRow = ty * width;
            int dstRow = cy * width;
            for (int x = 0; x < width; x++) {
                int argb = src[srcRow + x];
                int alpha = (argb >> 24) & 0xFF;
                int red = (argb >> 16) & 0xFF;
                int green = (argb >> 8) & 0xFF;
                int blue = argb & 0xFF;

                int gray = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));
                dst[dstRow + x] = (alpha << 24) | (gray << 16) | (gray << 8) | gray;
            }
        }
    }

    private static void processBrightness(int[] src, int[] dst, int width, int haloTop, int coreHeight, int delta) {
        for (int cy = 0; cy < coreHeight; cy++) {
            int ty = haloTop + cy;
            int srcRow = ty * width;
            int dstRow = cy * width;
            for (int x = 0; x < width; x++) {
                int argb = src[srcRow + x];
                int alpha = (argb >> 24) & 0xFF;
                int red = clamp(((argb >> 16) & 0xFF) + delta);
                int green = clamp(((argb >> 8) & 0xFF) + delta);
                int blue = clamp((argb & 0xFF) + delta);

                dst[dstRow + x] = (alpha << 24) | (red << 16) | (green << 8) | blue;
            }
        }
    }

    private static void processBoxBlur(int[] src, int[] dst, int width, int tileHeight, int haloTop, int coreHeight) {
        for (int cy = 0; cy < coreHeight; cy++) {
            int ty = haloTop + cy;
            int dstRow = cy * width;
            for (int x = 0; x < width; x++) {
                int sumRed = 0;
                int sumGreen = 0;
                int sumBlue = 0;

                for (int dy = -1; dy <= 1; dy++) {
                    int ny = clampIndex(ty + dy, 0, tileHeight - 1);
                    int neighborRow = ny * width;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = clampIndex(x + dx, 0, width - 1);
                        int neighborRgb = src[neighborRow + nx];
                        sumRed += (neighborRgb >> 16) & 0xFF;
                        sumGreen += (neighborRgb >> 8) & 0xFF;
                        sumBlue += neighborRgb & 0xFF;
                    }
                }

                int alpha = (src[ty * width + x] >> 24) & 0xFF;
                int avgRed = clamp((int) Math.round(sumRed / 9.0));
                int avgGreen = clamp((int) Math.round(sumGreen / 9.0));
                int avgBlue = clamp((int) Math.round(sumBlue / 9.0));

                dst[dstRow + x] = (alpha << 24) | (avgRed << 16) | (avgGreen << 8) | avgBlue;
            }
        }
    }

    private static void processSobel(int[] src, int[] dst, int width, int tileHeight, int haloTop, int coreHeight) {
        // Compute grayscale luminance for the entire tile (including halo rows)
        int[] luminance = new int[width * tileHeight];
        for (int i = 0; i < src.length; i++) {
            int argb = src[i];
            int red = (argb >> 16) & 0xFF;
            int green = (argb >> 8) & 0xFF;
            int blue = argb & 0xFF;
            luminance[i] = clamp((int) Math.round(0.299 * red + 0.587 * green + 0.114 * blue));
        }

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

        for (int cy = 0; cy < coreHeight; cy++) {
            int ty = haloTop + cy;
            int dstRow = cy * width;
            for (int x = 0; x < width; x++) {
                int gx = 0;
                int gy = 0;

                for (int ky = -1; ky <= 1; ky++) {
                    int ny = clampIndex(ty + ky, 0, tileHeight - 1);
                    int neighborRow = ny * width;
                    for (int kx = -1; kx <= 1; kx++) {
                        int nx = clampIndex(x + kx, 0, width - 1);
                        int gray = luminance[neighborRow + nx];
                        gx += gray * kernelX[ky + 1][kx + 1];
                        gy += gray * kernelY[ky + 1][kx + 1];
                    }
                }

                int magnitude = clamp((int) Math.round(Math.hypot(gx, gy)));
                int alpha = (src[ty * width + x] >> 24) & 0xFF;
                dst[dstRow + x] = (alpha << 24) | (magnitude << 16) | (magnitude << 8) | magnitude;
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
