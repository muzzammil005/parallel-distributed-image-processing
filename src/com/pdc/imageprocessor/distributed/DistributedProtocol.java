package com.pdc.imageprocessor.distributed;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Shared constants and binary framing helpers for Phase 4 socket communication
 * between MasterClient and WorkerServer. Uses DataInputStream/DataOutputStream
 * instead of Java object serialization.
 */
public final class DistributedProtocol {

    public static final int OP_GRAYSCALE = 1;
    public static final int OP_BRIGHTNESS = 2;
    public static final int OP_BOX_BLUR = 3;
    public static final int OP_SOBEL_EDGE = 4;
    public static final int OP_PING = 99;
    public static final int PING_ACK = 0x504F4E47; // "PONG"

    private DistributedProtocol() {
    }

    public static class TileRequest {
        public final long jobId;
        public final int operation;
        public final int brightnessDelta;
        public final int fullWidth;
        public final int fullHeight;
        public final int startY;
        public final int endY;
        public final int haloTop;
        public final int haloBottom;
        public final int tileWidth;
        public final int tileHeight;
        public final int[] pixels;

        public TileRequest(long jobId, int operation, int brightnessDelta,
                           int fullWidth, int fullHeight, int startY, int endY,
                           int haloTop, int haloBottom, int tileWidth, int tileHeight,
                           int[] pixels) {
            this.jobId = jobId;
            this.operation = operation;
            this.brightnessDelta = brightnessDelta;
            this.fullWidth = fullWidth;
            this.fullHeight = fullHeight;
            this.startY = startY;
            this.endY = endY;
            this.haloTop = haloTop;
            this.haloBottom = haloBottom;
            this.tileWidth = tileWidth;
            this.tileHeight = tileHeight;
            this.pixels = pixels;
        }
    }

    public static class TileResponse {
        public final long jobId;
        public final int startY;
        public final int endY;
        public final int outWidth;
        public final int outHeight;
        public final int[] processedCorePixels;

        public TileResponse(long jobId, int startY, int endY,
                            int outWidth, int outHeight, int[] processedCorePixels) {
            this.jobId = jobId;
            this.startY = startY;
            this.endY = endY;
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            this.processedCorePixels = processedCorePixels;
        }
    }

    public static void writeRequest(DataOutputStream out, TileRequest req) throws IOException {
        out.writeLong(req.jobId);
        out.writeInt(req.operation);
        out.writeInt(req.brightnessDelta);
        out.writeInt(req.fullWidth);
        out.writeInt(req.fullHeight);
        out.writeInt(req.startY);
        out.writeInt(req.endY);
        out.writeInt(req.haloTop);
        out.writeInt(req.haloBottom);
        out.writeInt(req.tileWidth);
        out.writeInt(req.tileHeight);
        for (int pixel : req.pixels) {
            out.writeInt(pixel);
        }
        out.flush();
    }

    public static TileRequest readRequest(DataInputStream in) throws IOException {
        long jobId = in.readLong();
        int operation = in.readInt();
        return readRequestBody(in, jobId, operation);
    }

    public static TileRequest readRequestBody(DataInputStream in, long jobId, int operation) throws IOException {
        int brightnessDelta = in.readInt();
        int fullWidth = in.readInt();
        int fullHeight = in.readInt();
        int startY = in.readInt();
        int endY = in.readInt();
        int haloTop = in.readInt();
        int haloBottom = in.readInt();
        int tileWidth = in.readInt();
        int tileHeight = in.readInt();

        int count = tileWidth * tileHeight;
        int[] pixels = new int[count];
        for (int i = 0; i < count; i++) {
            pixels[i] = in.readInt();
        }

        return new TileRequest(jobId, operation, brightnessDelta,
                fullWidth, fullHeight, startY, endY,
                haloTop, haloBottom, tileWidth, tileHeight, pixels);
    }

    public static void writeResponse(DataOutputStream out, TileResponse res) throws IOException {
        out.writeLong(res.jobId);
        out.writeInt(res.startY);
        out.writeInt(res.endY);
        out.writeInt(res.outWidth);
        out.writeInt(res.outHeight);
        for (int pixel : res.processedCorePixels) {
            out.writeInt(pixel);
        }
        out.flush();
    }

    public static TileResponse readResponse(DataInputStream in) throws IOException {
        long jobId = in.readLong();
        int startY = in.readInt();
        int endY = in.readInt();
        int outWidth = in.readInt();
        int outHeight = in.readInt();

        int count = outWidth * outHeight;
        int[] pixels = new int[count];
        for (int i = 0; i < count; i++) {
            pixels[i] = in.readInt();
        }

        return new TileResponse(jobId, startY, endY, outWidth, outHeight, pixels);
    }
}
