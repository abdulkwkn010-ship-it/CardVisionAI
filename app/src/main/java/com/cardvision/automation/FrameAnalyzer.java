package com.cardvision.automation;

import android.graphics.PointF;
import android.util.Log;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Symbol-level matcher for two circular cards.
 * It segments colored picture components inside each card and compares
 * each BASE symbol with each YOUR CARD symbol using shape and color.
 */
public final class FrameAnalyzer {
    private static final String TAG = "CardVision-Analyzer";
    private static final double MIN_SHAPE_SCORE = 0.035;
    private static final double MIN_COLOR_CORRELATION = 0.55;

    private FrameAnalyzer() {}

    public static final class MatchResult {
        public final boolean cardsFound;
        public final boolean candidateFound;
        public final PointF basePoint;
        public final PointF yourCardPoint;
        public final float candidateWidth;
        public final float candidateHeight;
        public final int goodMatches;
        public final String message;

        MatchResult(boolean cardsFound, boolean candidateFound,
                    PointF basePoint, PointF yourCardPoint,
                    float candidateWidth, float candidateHeight,
                    int goodMatches, String message) {
            this.cardsFound = cardsFound;
            this.candidateFound = candidateFound;
            this.basePoint = basePoint;
            this.yourCardPoint = yourCardPoint;
            this.candidateWidth = candidateWidth;
            this.candidateHeight = candidateHeight;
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

    private static final class Symbol {
        final Rect bounds;
        final MatOfPoint contour;
        final Mat colorHistogram;
        Symbol(Rect bounds, MatOfPoint contour, Mat colorHistogram) {
            this.bounds = bounds;
            this.contour = contour;
            this.colorHistogram = colorHistogram;
        }
        void release() {
            contour.release();
            colorHistogram.release();
        }
    }

    public static MatchResult analyze(Mat rgbaFrame) {
        if (rgbaFrame == null || rgbaFrame.empty()) return empty("No screen frame available.");

        Mat gray = new Mat();
        Mat blurred = new Mat();
        Mat circles = new Mat();
        Mat hsv = new Mat();
        Mat rgb = new Mat();
        Mat colorMask = new Mat();
        Mat baseMask = new Mat();
        Mat cardMask = new Mat();
        List<Symbol> baseSymbols = new ArrayList<>();
        List<Symbol> cardSymbols = new ArrayList<>();

        try {
            Imgproc.cvtColor(rgbaFrame, gray, Imgproc.COLOR_RGBA2GRAY);
            Imgproc.medianBlur(gray, blurred, 5);
            double minRadius = rgbaFrame.cols() * 0.17;
            double maxRadius = rgbaFrame.cols() * 0.46;
            Imgproc.HoughCircles(blurred, circles, Imgproc.HOUGH_GRADIENT,
                    1.2, rgbaFrame.rows() * 0.08, 110, 55,
                    (int) minRadius, (int) maxRadius);

            List<Circle> found = new ArrayList<>();
            for (int i = 0; i < circles.cols(); i++) {
                double[] c = circles.get(0, i);
                if (c != null && c.length >= 3
                        && c[0] > rgbaFrame.cols() * 0.20
                        && c[0] < rgbaFrame.cols() * 0.80
                        && c[1] > rgbaFrame.rows() * 0.20
                        && c[1] < rgbaFrame.rows() * 0.85) {
                    found.add(new Circle(new Point(c[0], c[1]), c[2]));
                }
            }
            if (found.size() < 2) return empty("Could not locate both card circles.");

            found.sort(Comparator.comparingDouble(c -> c.center.y));
            Circle base = found.get(0);
            Circle card = found.get(found.size() - 1);

            Imgproc.cvtColor(rgbaFrame, rgb, Imgproc.COLOR_RGBA2RGB);
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV);
            Core.inRange(hsv, new Scalar(0, 55, 65), new Scalar(180, 255, 255), colorMask);
            Imgproc.morphologyEx(colorMask, colorMask, Imgproc.MORPH_CLOSE,
                    Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3)));

            baseMask = circleMask(gray.size(), base, 0.78);
            cardMask = circleMask(gray.size(), card, 0.78);
            Core.bitwise_and(colorMask, baseMask, baseMask);
            Core.bitwise_and(colorMask, cardMask, cardMask);

            baseSymbols = extractSymbols(hsv, baseMask);
            cardSymbols = extractSymbols(hsv, cardMask);
            if (baseSymbols.isEmpty() || cardSymbols.isEmpty()) {
                return new MatchResult(true, false, null, null, 0, 0, 0,
                        "Cards found; separating individual symbols.");
            }

            double bestScore = Double.MAX_VALUE;
            double secondScore = Double.MAX_VALUE;
            Symbol bestBase = null;
            Symbol bestCard = null;
            int comparisons = 0;

            for (Symbol b : baseSymbols) {
                for (Symbol y : cardSymbols) {
                    double shape = Imgproc.matchShapes(
                            b.contour, y.contour,
                            Imgproc.CONTOURS_MATCH_I1, 0);
                    double color = histogramSimilarity(b.colorHistogram, y.colorHistogram);
                    comparisons++;
                    if (!Double.isFinite(shape) || !Double.isFinite(color)) continue;
                    if (shape > MIN_SHAPE_SCORE || color < MIN_COLOR_CORRELATION) continue;

                    // Shape is the primary signal; color breaks ties between similar silhouettes.
                    double score = shape + (1.0 - color) * 0.025;
                    if (score < bestScore) {
                        secondScore = bestScore;
                        bestScore = score;
                        bestBase = b;
                        bestCard = y;
                    } else if (score < secondScore) {
                        secondScore = score;
                    }
                }
            }

            if (bestCard == null) {
                return new MatchResult(true, false, null, null, 0, 0, comparisons,
                        "Cards found; no confident symbol match yet.");
            }

            // Reject ambiguous cases where two different pairs score almost equally.
            if (secondScore < Double.MAX_VALUE && secondScore - bestScore < 0.0025) {
                return new MatchResult(true, false, null, null, 0, 0, comparisons,
                        "Several similar symbols; waiting for a clearer match.");
            }

            Rect r = bestCard.bounds;
            PointF baseCenter = new PointF(
                    (float) (bestBase.bounds.x + bestBase.bounds.width / 2.0),
                    (float) (bestBase.bounds.y + bestBase.bounds.height / 2.0));
            PointF cardCenter = new PointF(
                    (float) (r.x + r.width / 2.0),
                    (float) (r.y + r.height / 2.0));
            return new MatchResult(true, true, baseCenter, cardCenter,
                    r.width, r.height, comparisons,
                    "Individual shared-symbol candidate found; verify manually.");

        } catch (Exception e) {
            Log.e(TAG, "Symbol analysis failed.", e);
            return empty("Symbol analysis error: " + e.getMessage());
        } finally {
            for (Symbol s : baseSymbols) s.release();
            for (Symbol s : cardSymbols) s.release();
            gray.release();
            blurred.release();
            circles.release();
            hsv.release();
            rgb.release();
            colorMask.release();
            baseMask.release();
            cardMask.release();
        }
    }

    private static List<Symbol> extractSymbols(Mat hsv, Mat mask) {
        List<Symbol> symbols = new ArrayList<>();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S);
            for (int i = 1; i < stats.rows(); i++) {
                int x = (int) stats.get(i, Imgproc.CC_STAT_LEFT)[0];
                int y = (int) stats.get(i, Imgproc.CC_STAT_TOP)[0];
                int w = (int) stats.get(i, Imgproc.CC_STAT_WIDTH)[0];
                int h = (int) stats.get(i, Imgproc.CC_STAT_HEIGHT)[0];
                int area = (int) stats.get(i, Imgproc.CC_STAT_AREA)[0];

                if (area < 35 || area > 2200 || w < 8 || h < 8
                        || w > 100 || h > 100 || w > h * 2.2 || h > w * 2.2) continue;

                Rect bounds = new Rect(x, y, w, h);
                Mat component = labels.submat(bounds);
                Mat binary = new Mat();
                Core.compare(component, new Scalar(i), binary, Core.CMP_EQ);
                component.release();

                List<MatOfPoint> contours = new ArrayList<>();
                Mat contourInput = binary.clone();
                Imgproc.findContours(contourInput, contours, new Mat(),
                        Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                contourInput.release();
                if (contours.isEmpty()) {
                    binary.release();
                    continue;
                }
                MatOfPoint largest = contours.get(0);
                for (MatOfPoint contour : contours) {
                    if (Imgproc.contourArea(contour) > Imgproc.contourArea(largest)) {
                        largest = contour;
                    }
                }
                Mat hist = colorHistogram(hsv.submat(bounds), binary);
                symbols.add(new Symbol(bounds, largest, hist));
                for (MatOfPoint contour : contours) {
                    if (contour != largest) contour.release();
                }
                binary.release();
            }
        } finally {
            labels.release();
            stats.release();
            centroids.release();
        }
        return symbols;
    }

    private static double histogramSimilarity(Mat a, Mat b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int row = 0; row < a.rows(); row++) {
            for (int col = 0; col < a.cols(); col++) {
                double av = a.get(row, col)[0];
                double bv = b.get(row, col)[0];
                dot += av * bv;
                normA += av * av;
                normB += bv * bv;
            }
        }
        if (normA <= 0 || normB <= 0) return 0;
        return dot / Math.sqrt(normA * normB);
    }

    private static Mat colorHistogram(Mat hsvCrop, Mat mask) {
        Mat hist = new Mat();
        MatOfInt channels = new MatOfInt(0, 1);
        MatOfInt histSize = new MatOfInt(18, 8);
        MatOfFloat ranges = new MatOfFloat(0, 180, 0, 256);
        try {
            Imgproc.calcHist(Arrays.asList(hsvCrop), channels, mask, hist, histSize, ranges);
            Core.normalize(hist, hist, 1, 0, Core.NORM_L1);
            return hist;
        } finally {
            hsvCrop.release();
            channels.release();
            histSize.release();
            ranges.release();
        }
    }

    private static Mat circleMask(Size size, Circle circle, double scale) {
        Mat mask = Mat.zeros((int) size.height, (int) size.width, CvType.CV_8UC1);
        Imgproc.circle(mask, circle.center, (int) (circle.radius * scale),
                new Scalar(255), -1);
        return mask;
    }

    private static MatchResult empty(String message) {
        return new MatchResult(false, false, null, null, 0, 0, 0, message);
    }
}
