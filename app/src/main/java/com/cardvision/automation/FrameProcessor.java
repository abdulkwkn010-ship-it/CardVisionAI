package com.cardvision.automation;

import android.graphics.Bitmap;
import android.media.Image;
import android.util.Log;

import org.opencv.android.OpenCVLoader;
import org.opencv.android.Utils;
import org.opencv.core.Mat;

import java.nio.ByteBuffer;

/** Converts MediaProjection frames into OpenCV images for analysis. */
public final class FrameProcessor {
    private static final String TAG = "CardVision-Frame";
    private static final int MAX_WIDTH = 420;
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
            return new FrameAnalyzer.MatchResult(false, false, null, null, 0, 0, 0,
                    "No frame received.");
        }
        if (!initialize()) {
            return new FrameAnalyzer.MatchResult(false, false, null, null, 0, 0, 0,
                    "OpenCV initialization failed.");
        }

        Image.Plane[] planes = image.getPlanes();
        if (planes.length == 0) {
            return new FrameAnalyzer.MatchResult(false, false, null, null, 0, 0, 0,
                    "Frame has no pixel plane.");
        }

        Image.Plane plane = planes[0];
        ByteBuffer buffer = plane.getBuffer();
        int width = image.getWidth();
        int height = image.getHeight();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();

        // Remove row padding; ImageReader commonly pads each row beyond width*4.
        byte[] packedRgba = new byte[width * height * 4];
        int rowPadding = rowStride - pixelStride * width;
        byte[] padded = new byte[rowStride * height];
        buffer.rewind();
        int bytesToRead = Math.min(buffer.remaining(), padded.length);
        buffer.get(padded, 0, bytesToRead);

        for (int y = 0; y < height; y++) {
            int sourceRow = y * rowStride;
            int targetRow = y * width * 4;
            for (int x = 0; x < width; x++) {
                int src = sourceRow + x * pixelStride;
                int dst = targetRow + x * 4;
                if (src + 3 < padded.length) {
                    packedRgba[dst] = padded[src];
                    packedRgba[dst + 1] = padded[src + 1];
                    packedRgba[dst + 2] = padded[src + 2];
                    packedRgba[dst + 3] = padded[src + 3];
                }
            }
        }

        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(packedRgba));

        int scaledHeight = Math.max(1, Math.round(height * (MAX_WIDTH / (float) width)));
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, MAX_WIDTH, scaledHeight, true);
        if (scaled != bitmap) bitmap.recycle();

        Mat rgba = new Mat();
        try {
            Utils.bitmapToMat(scaled, rgba);
            FrameAnalyzer.MatchResult scaledResult = FrameAnalyzer.analyze(rgba);

            // Analyzer coordinates use the reduced image; accessibility taps need
            // coordinates in the original display's pixel space.
            float coordinateScale = width / (float) MAX_WIDTH;
            android.graphics.PointF basePoint = scaledResult.basePoint == null ? null
                    : new android.graphics.PointF(
                            scaledResult.basePoint.x * coordinateScale,
                            scaledResult.basePoint.y * coordinateScale);
            android.graphics.PointF cardPoint = scaledResult.yourCardPoint == null ? null
                    : new android.graphics.PointF(
                            scaledResult.yourCardPoint.x * coordinateScale,
                            scaledResult.yourCardPoint.y * coordinateScale);

            return new FrameAnalyzer.MatchResult(
                    scaledResult.cardsFound, scaledResult.candidateFound,
                    basePoint, cardPoint,
                    scaledResult.candidateWidth * coordinateScale,
                    scaledResult.candidateHeight * coordinateScale,
                    scaledResult.goodMatches, scaledResult.message);
        } finally {
            rgba.release();
            scaled.recycle();
        }
    }
}
