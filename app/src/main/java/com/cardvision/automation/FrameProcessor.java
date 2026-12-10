package com.cardvision.automation;

import android.graphics.Bitmap;
import android.media.Image;
import android.util.Log;

import org.opencv.android.OpenCVLoader;
import org.opencv.android.Utils;
import org.opencv.core.Mat;

import java.nio.ByteBuffer;

/** Downsamples MediaProjection frames while reading them to avoid full-size copies. */
public final class FrameProcessor {
    private static final String TAG = "CardVision-Frame";
    private static final int ANALYSIS_WIDTH = 420;
    private static boolean openCvReady;

    private FrameProcessor() {}

    public static synchronized boolean initialize() {
        if (!openCvReady) {
            openCvReady = OpenCVLoader.initLocal();
            if (!openCvReady) Log.e(TAG, "OpenCV native library failed to initialize.");
            else Log.i(TAG, "OpenCV initialized.");
        }
        return openCvReady;
    }

    public static FrameAnalyzer.MatchResult process(Image image) {
        if (image == null) {
            return failure("No frame received.");
        }
        if (!initialize()) {
            return failure("OpenCV initialization failed.");
        }

        Image.Plane[] planes = image.getPlanes();
        if (planes.length == 0) return failure("Frame has no pixel plane.");

        Image.Plane plane = planes[0];
        ByteBuffer buffer = plane.getBuffer();
        int sourceWidth = image.getWidth();
        int sourceHeight = image.getHeight();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();

        // Sample directly from the original plane into a small bitmap.
        // This avoids allocating/copying a full 1080p+ frame on every analysis.
        int targetHeight = Math.max(1,
                Math.round(sourceHeight * (ANALYSIS_WIDTH / (float) sourceWidth)));
        byte[] sampledRgba = new byte[ANALYSIS_WIDTH * targetHeight * 4];
        int start = buffer.position();
        int limit = buffer.limit();

        for (int y = 0; y < targetHeight; y++) {
            int sourceY = Math.min(sourceHeight - 1,
                    (int) ((long) y * sourceHeight / targetHeight));
            int sourceRow = start + sourceY * rowStride;
            int targetRow = y * ANALYSIS_WIDTH * 4;
            for (int x = 0; x < ANALYSIS_WIDTH; x++) {
                int sourceX = Math.min(sourceWidth - 1,
                        (int) ((long) x * sourceWidth / ANALYSIS_WIDTH));
                int src = sourceRow + sourceX * pixelStride;
                int dst = targetRow + x * 4;
                if (src >= 0 && src + 3 < limit) {
                    sampledRgba[dst] = buffer.get(src);
                    sampledRgba[dst + 1] = buffer.get(src + 1);
                    sampledRgba[dst + 2] = buffer.get(src + 2);
                    sampledRgba[dst + 3] = buffer.get(src + 3);
                }
            }
        }

        Bitmap sampled = Bitmap.createBitmap(
                ANALYSIS_WIDTH, targetHeight, Bitmap.Config.ARGB_8888);
        sampled.copyPixelsFromBuffer(ByteBuffer.wrap(sampledRgba));

        Mat rgba = new Mat();
        try {
            Utils.bitmapToMat(sampled, rgba);
            FrameAnalyzer.MatchResult result = FrameAnalyzer.analyze(rgba);
            long signature = computeCardFrameSignature(sampled);

            float scaleX = sourceWidth / (float) ANALYSIS_WIDTH;
            float scaleY = sourceHeight / (float) targetHeight;
            android.graphics.PointF basePoint = result.basePoint == null ? null
                    : new android.graphics.PointF(
                            result.basePoint.x * scaleX, result.basePoint.y * scaleY);
            android.graphics.PointF cardPoint = result.yourCardPoint == null ? null
                    : new android.graphics.PointF(
                            result.yourCardPoint.x * scaleX, result.yourCardPoint.y * scaleY);

            return new FrameAnalyzer.MatchResult(
                    result.cardsFound, result.candidateFound,
                    basePoint, cardPoint,
                    result.baseCandidateWidth * scaleX,
                    result.baseCandidateHeight * scaleY,
                    result.candidateWidth * scaleX,
                    result.candidateHeight * scaleY,
                    result.goodMatches, result.message, signature);
        } finally {
            rgba.release();
            sampled.recycle();
        }
    }

    // Coarse perceptual signature: a card transition changes many sampled cells.
    private static long computeCardFrameSignature(Bitmap bitmap) {
        int[] values = new int[64];
        long hash = 0L;
        long total = 0L;
        for (int gy = 0; gy < 8; gy++) {
            for (int gx = 0; gx < 8; gx++) {
                int x = Math.min(bitmap.getWidth() - 1,
                        Math.round((0.15f + gx * 0.10f) * bitmap.getWidth()));
                int y = Math.min(bitmap.getHeight() - 1,
                        Math.round((0.20f + gy * (0.60f / 7f)) * bitmap.getHeight()));
                int pixel = bitmap.getPixel(x, y);
                int gray = (((pixel >> 16) & 255) * 30
                        + ((pixel >> 8) & 255) * 59 + (pixel & 255) * 11) / 100;
                values[gy * 8 + gx] = gray;
                total += gray;
            }
        }
        int mean = (int) (total / 64);
        for (int i = 0; i < 64; i++) {
            if (values[i] >= mean) hash |= (1L << i);
        }
        return hash;
    }

    private static FrameAnalyzer.MatchResult failure(String message) {
        return new FrameAnalyzer.MatchResult(false, false, null, null, 0, 0, 0, message);
    }
}
