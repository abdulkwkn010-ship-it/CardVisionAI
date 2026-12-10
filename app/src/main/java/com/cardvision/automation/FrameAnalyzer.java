package com.cardvision.automation;

import android.graphics.PointF;
import android.util.Log;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.DMatch;
import org.opencv.core.KeyPoint;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDMatch;
import org.opencv.core.MatOfKeyPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.features2d.AKAZE;
import org.opencv.features2d.DescriptorMatcher;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * First-pass visual matcher for the two circular game cards.
 *
 * It finds the two largest card outlines, extracts local AKAZE features,
 * and looks for descriptor matches between BASE and YOUR CARD.
 *
 * This is deliberately a candidate detector, not a guaranteed emoji classifier.
 * Coordinates returned are relative to the supplied frame.
 */
public final class FrameAnalyzer {
    private static final String TAG = "CardVision-Analyzer";

    private FrameAnalyzer() {}

    public static final class MatchResult {
        public final boolean cardsFound;
        public final boolean candidateFound;
        public final PointF basePoint;
        public final PointF yourCardPoint;
        public final int goodMatches;
        public final String message;

        MatchResult(boolean cardsFound, boolean candidateFound,
                    PointF basePoint, PointF yourCardPoint,
                    int goodMatches, String message) {
            this.cardsFound = cardsFound;
            this.candidateFound = candidateFound;
            this.basePoint = basePoint;
            this.yourCardPoint = yourCardPoint;
            this.goodMatches = goodMatches;
            this.message = message;
        }
    }

    private static final class Circle {
        final Point center;
        final double radius;

        Circle(Point center, double radius) {
            this.center = center;
            this.radius = radius;
        }
    }

    public static MatchResult analyze(Mat rgbaFrame) {
        if (rgbaFrame == null || rgbaFrame.empty()) {
            return empty("No screen frame available.");
        }

        Mat gray = new Mat();
        Mat blurred = new Mat();
        Mat circles = new Mat();
        Mat baseMask = new Mat();
        Mat cardMask = new Mat();
        Mat baseDescriptors = new Mat();
        Mat cardDescriptors = new Mat();
        MatOfKeyPoint baseKeypoints = new MatOfKeyPoint();
        MatOfKeyPoint cardKeypoints = new MatOfKeyPoint();

        try {
            Imgproc.cvtColor(rgbaFrame, gray, Imgproc.COLOR_RGBA2GRAY);
            Imgproc.medianBlur(gray, blurred, 5);

            double minRadius = rgbaFrame.cols() * 0.17;
            double maxRadius = rgbaFrame.cols() * 0.46;
            Imgproc.HoughCircles(
                    blurred, circles, Imgproc.HOUGH_GRADIENT,
                    1.2, rgbaFrame.rows() * 0.08,
                    110, 55, (int) minRadius, (int) maxRadius);

            List<Circle> found = new ArrayList<>();
            for (int i = 0; i < circles.cols(); i++) {
                double[] c = circles.get(0, i);
                if (c != null && c.length >= 3) {
                    found.add(new Circle(new Point(c[0], c[1]), c[2]));
                }
            }

            if (found.size() < 2) {
                return empty("Could not confidently locate both card circles.");
            }

            found.sort(Comparator.comparingDouble(c -> c.center.y));
            Circle base = found.get(0);
            Circle yourCard = found.get(found.size() - 1);

            // Restrict feature extraction to the interior of each detected circle.
            baseMask = circleMask(gray.size(), base, 0.78);
            cardMask = circleMask(gray.size(), yourCard, 0.78);

            AKAZE detector = AKAZE.create();
            detector.detectAndCompute(gray, baseMask, baseKeypoints, baseDescriptors);
            detector.detectAndCompute(gray, cardMask, cardKeypoints, cardDescriptors);

            if (baseDescriptors.empty() || cardDescriptors.empty()
                    || baseKeypoints.rows() < 4 || cardKeypoints.rows() < 4) {
                return new MatchResult(true, false, null, null, 0,
                        "Cards found, but there are not enough visual features yet.");
            }

            DescriptorMatcher matcher =
                    DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING);
            List<MatOfDMatch> pairs = new ArrayList<>();
            matcher.knnMatch(baseDescriptors, cardDescriptors, pairs, 2);

            KeyPoint[] basePoints = baseKeypoints.toArray();
            KeyPoint[] cardPoints = cardKeypoints.toArray();

            int bestCount = 0;
            double bestX = 0;
            double bestY = 0;
            double bestDistance = Double.MAX_VALUE;

            for (MatOfDMatch pair : pairs) {
                DMatch[] candidates = pair.toArray();
                if (candidates.length >= 2) {
                    DMatch first = candidates[0];
                    DMatch second = candidates[1];

                    // Lowe ratio test reduces ambiguous descriptor matches.
                    if (first.distance < 0.72f * second.distance
                            && first.distance < 55
                            && first.trainIdx < cardPoints.length
                            && first.queryIdx < basePoints.length) {
                        KeyPoint target = cardPoints[first.trainIdx];
                        bestCount++;
                        if (first.distance < bestDistance) {
                            bestDistance = first.distance;
                            bestX = target.pt.x;
                            bestY = target.pt.y;
                        }
                    }
                }
                pair.release();
            }

            boolean candidate = bestCount >= 4;
            if (!candidate) {
                return new MatchResult(true, false, null, null, bestCount,
                        "Both cards located; no reliable shared-symbol candidate yet.");
            }

            PointF basePoint = new PointF(
                    (float) base.center.x, (float) base.center.y);
            PointF cardPoint = new PointF((float) bestX, (float) bestY);

            return new MatchResult(true, true, basePoint, cardPoint, bestCount,
                    "Possible match found. Verify before tapping.");

        } catch (Exception e) {
            Log.e(TAG, "Frame analysis failed.", e);
            return empty("Analysis error: " + e.getMessage());
        } finally {
            gray.release();
            blurred.release();
            circles.release();
            baseMask.release();
            cardMask.release();
            baseDescriptors.release();
            cardDescriptors.release();
            baseKeypoints.release();
            cardKeypoints.release();
        }
    }

    private static Mat circleMask(Size size, Circle circle, double scale) {
        Mat mask = Mat.zeros((int) size.height, (int) size.width, CvType.CV_8UC1);
        Imgproc.circle(mask, circle.center, (int) (circle.radius * scale),
                new Scalar(255), -1);
        return mask;
    }

    private static MatchResult empty(String message) {
        return new MatchResult(false, false, null, null, 0, message);
    }
}
