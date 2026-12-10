package com.cardvision.automation;

import android.graphics.PointF;
import android.util.Log;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Symbol-level matcher: isolate colored objects on each card, then compare
 * normalized symbol crops across rotations. No tapping is performed.
 */
public final class FrameAnalyzer {
    private static final String TAG = "CardVision-Analyzer";
    private static final double MIN_TEMPLATE_SCORE = 0.82;
    private static final double MIN_SCORE_GAP = 0.025;

    private FrameAnalyzer() {}

    public static final class MatchResult {
        public final boolean cardsFound;
        public final boolean candidateFound;
        public final PointF basePoint;
        public final PointF yourCardPoint;
        public final float baseCandidateWidth;
        public final float baseCandidateHeight;
        public final float candidateWidth;
        public final float candidateHeight;
        public final int goodMatches;
        public final String message;
        public final long frameSignature;

        MatchResult(boolean cardsFound, boolean candidateFound,
                    PointF basePoint, PointF yourCardPoint,
                    float candidateWidth, float candidateHeight,
                    int goodMatches, String message) {
            this(cardsFound, candidateFound, basePoint, yourCardPoint,
                    0, 0, candidateWidth, candidateHeight, goodMatches, message, 0L);
        }

        MatchResult(boolean cardsFound, boolean candidateFound,
                    PointF basePoint, PointF yourCardPoint,
                    float baseCandidateWidth, float baseCandidateHeight,
                    float candidateWidth, float candidateHeight,
                    int goodMatches, String message, long frameSignature) {
            this.cardsFound = cardsFound;
            this.candidateFound = candidateFound;
            this.basePoint = basePoint;
            this.yourCardPoint = yourCardPoint;
            this.baseCandidateWidth = baseCandidateWidth;
            this.baseCandidateHeight = baseCandidateHeight;
            this.candidateWidth = candidateWidth;
            this.candidateHeight = candidateHeight;
            this.goodMatches = goodMatches;
            this.message = message;
            this.frameSignature = frameSignature;
        }
    }

    private static final class PairCandidate {
        final Symbol base;
        final Symbol card;
        final double coarseScore;
        PairCandidate(Symbol base, Symbol card, double coarseScore) {
            this.base = base;
            this.card = card;
            this.coarseScore = coarseScore;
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
        final Mat normalized;
        final Mat coarse;
        final List<Mat> coarseRotations = new ArrayList<>();
        Symbol(Rect bounds, Mat normalized) {
            this.bounds = bounds;
            this.normalized = normalized;
            coarse = new Mat();
            Imgproc.resize(normalized, coarse, new Size(32, 32), 0, 0, Imgproc.INTER_AREA);
            // Cheap first pass: eight rotations at half resolution.
            Point center = new Point(16, 16);
            for (int angle = 0; angle < 360; angle += 45) {
                Mat matrix = Imgproc.getRotationMatrix2D(center, angle, 1.0);
                Mat variant = new Mat();
                Imgproc.warpAffine(coarse, variant, matrix, new Size(32, 32),
                        Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(255));
                matrix.release();
                coarseRotations.add(variant);
            }
        }
        void release() {
            normalized.release();
            coarse.release();
            for (Mat variant : coarseRotations) variant.release();
            coarseRotations.clear();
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
                    Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5)));

            baseMask = circleMask(gray.size(), base, 0.78);
            cardMask = circleMask(gray.size(), card, 0.78);
            Core.bitwise_and(colorMask, baseMask, baseMask);
            Core.bitwise_and(colorMask, cardMask, cardMask);

            baseSymbols = extractSymbols(rgb, baseMask);
            cardSymbols = extractSymbols(rgb, cardMask);
            if (baseSymbols.size() < 3 || cardSymbols.size() < 3) {
                return new MatchResult(true, false, null, null, 0, 0, 0,
                        "Cards found; symbols detected: base=" + baseSymbols.size() + ", your=" + cardSymbols.size() + ".");
            }

            // Accuracy-first baseline: refine EVERY detected symbol pair at full
            // resolution. Coarse top-three pruning caused true matches to be
            // discarded on difficult rotations, so do not use it until a
            // representative validation set proves it safe.
            int comparisons = 0;
            double bestScore = -1;
            double secondScore = -1;
            Symbol bestBase = null;
            Symbol bestCard = null;
            for (Symbol b : baseSymbols) {
                for (Symbol y : cardSymbols) {
                    double score = rotationMatchScore(b, y);
                    comparisons++;
                    if (score > bestScore) {
                        secondScore = bestScore;
                        bestScore = score;
                        bestBase = b;
                        bestCard = y;
                    } else if (score > secondScore) {
                        secondScore = score;
                    }
                }
            }

            if (bestCard == null || bestScore < MIN_TEMPLATE_SCORE) {
                return new MatchResult(true, false, null, null, 0, 0, comparisons,
                        "Cards found; no strong match. Best score=" + String.format(java.util.Locale.US, "%.3f", bestScore) + ", symbols base=" + baseSymbols.size() + ", your=" + cardSymbols.size() + ".");
            }
            if (secondScore >= 0 && bestScore - secondScore < MIN_SCORE_GAP) {
                return new MatchResult(true, false, null, null, 0, 0, comparisons,
                        "Ambiguous match. Best=" + String.format(java.util.Locale.US, "%.3f", bestScore) + ", second=" + String.format(java.util.Locale.US, "%.3f", secondScore) + ".");
            }

            Rect r = bestCard.bounds;
            PointF basePoint = new PointF(
                    (float) (bestBase.bounds.x + bestBase.bounds.width / 2.0),
                    (float) (bestBase.bounds.y + bestBase.bounds.height / 2.0));
            PointF cardPoint = new PointF(
                    (float) (r.x + r.width / 2.0),
                    (float) (r.y + r.height / 2.0));
            return new MatchResult(true, true, basePoint, cardPoint,
                    bestBase.bounds.width, bestBase.bounds.height,
                    r.width, r.height, comparisons,
                    "Individual shared-symbol candidate found; verify manually.", 0L);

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

    private static List<Symbol> extractSymbols(Mat rgb, Mat mask) {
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
                Mat hierarchy = new Mat();
                Imgproc.findContours(contourInput, contours, hierarchy,
                        Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                contourInput.release();
                hierarchy.release();
                binary.release();
                if (contours.isEmpty()) continue;
                double contourArea = Imgproc.contourArea(contours.get(0));
                for (MatOfPoint contour : contours) {
                    contour.release();
                }
                if (contourArea < 25) continue;

                Mat normalized = normalizeSymbol(rgb, bounds);
                if (normalized != null) symbols.add(new Symbol(bounds, normalized));
            }
        } finally {
            labels.release();
            stats.release();
            centroids.release();
        }
        return symbols;
    }

    private static Mat normalizeSymbol(Mat rgb, Rect bounds) {
        int pad = Math.max(3, (int) (Math.max(bounds.width, bounds.height) * 0.18));
        int x = Math.max(0, bounds.x - pad);
        int y = Math.max(0, bounds.y - pad);
        int right = Math.min(rgb.cols(), bounds.x + bounds.width + pad);
        int bottom = Math.min(rgb.rows(), bounds.y + bounds.height + pad);
        Mat crop = rgb.submat(new Rect(x, y, right - x, bottom - y));
        Mat resized = new Mat();
        Mat canvas = new Mat(64, 64, rgb.type(), new Scalar(255, 255, 255));
        try {
            double scale = 56.0 / Math.max(crop.cols(), crop.rows());
            Size size = new Size(Math.max(1, Math.round(crop.cols() * scale)),
                    Math.max(1, Math.round(crop.rows() * scale)));
            Imgproc.resize(crop, resized, size);
            int left = (64 - resized.cols()) / 2;
            int top = (64 - resized.rows()) / 2;
            Mat target = canvas.submat(new Rect(left, top, resized.cols(), resized.rows()));
            resized.copyTo(target);
            target.release();
            Mat normalized = new Mat();
            Imgproc.cvtColor(canvas, normalized, Imgproc.COLOR_RGB2GRAY);
            return normalized;
        } finally {
            crop.release();
            resized.release();
            canvas.release();
        }
    }

    private static double coarseRotationMatchScore(Symbol a, Symbol b) {
        double best = -1;
        Mat result = new Mat();
        try {
            for (Mat rotated : b.coarseRotations) {
                Imgproc.matchTemplate(a.coarse, rotated, result, Imgproc.TM_CCOEFF_NORMED);
                double score = result.get(0, 0)[0];
                if (Double.isFinite(score) && score > best) best = score;
            }
        } finally {
            result.release();
        }
        return best;
    }

    private static double rotationMatchScore(Symbol a, Symbol b) {
        double best = -1;
        Mat result = new Mat();
        Point center = new Point(32, 32);
        try {
            // Refine only shortlisted pairs at full resolution; create each
            // rotated view on demand so we don't retain 24 Mats per symbol.
            for (int angle = 0; angle < 360; angle += 15) {
                Mat matrix = Imgproc.getRotationMatrix2D(center, angle, 1.0);
                Mat rotated = new Mat();
                try {
                    Imgproc.warpAffine(b.normalized, rotated, matrix, new Size(64, 64),
                            Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(255));
                    Imgproc.matchTemplate(a.normalized, rotated, result, Imgproc.TM_CCOEFF_NORMED);
                    double score = result.get(0, 0)[0];
                    if (Double.isFinite(score) && score > best) best = score;
                    if (best >= 0.995) break;
                } finally {
                    matrix.release();
                    rotated.release();
                }
            }
        } finally {
            result.release();
        }
        return best;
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
