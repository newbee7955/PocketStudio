package cn.suishen.workshop.motion.posequery;

import java.util.List;

/** Visible anatomical landmarks in square coordinate units (x adjusted for frame aspect ratio). */
final class PoseFrame {
    static final int YES = 1, NO = -1, UNKNOWN = 0;
    final long time;
    final boolean decoded;
    final int[] background;
    final double[][] p;
    final double[] shoulder, hip;
    final double torso;

    PoseFrame(long time, double[][] p) {
        this(time, p, true);
    }

    PoseFrame(long time, double[][] p, boolean decoded) {
        this(time, p, decoded, null);
    }

    PoseFrame(long time, double[][] p, boolean decoded, int[] background) {
        this.time = time;
        this.decoded = decoded;
        this.background = background;
        this.p = p;
        shoulder = middle(11);
        hip = middle(23);
        torso = shoulder == null || hip == null ? 0 : distance(shoulder, hip);
    }

    boolean tracked() {
        return torso >= .045;
    }

    boolean follows(PoseFrame before) {
        if (!tracked() || !before.tracked()) return false;
        double ratio = torso / before.torso;
        return time > before.time && time - before.time <= 280 && ratio > .5 && ratio < 2
                && distance(hip, before.hip) < 1.5 * Math.max(torso, before.torso)
                && sameShot(before);
    }

    private boolean sameShot(PoseFrame before) {
        if (background == null || before.background == null) return true;
        int changed = 0;
        for (int i = 0; i < background.length; i++) {
            if (colorDifference(background[i], before.background[i]) > 65) changed++;
        }
        return changed * 2 < background.length;
    }

    boolean tracks(PoseQuery.State state, int side) {
        if (!tracked()) return false;
        switch (state) {
            case UPRIGHT:
                return (point(25) != null && point(27) != null) || (point(26) != null && point(28) != null);
            case BRACED:
                return point(15) != null && point(16) != null && middle(27) != null;
            case TUCKED:
            case PLANK:
                return point(15) != null && point(16) != null && footVisible(0) && footVisible(1);
            default:
                if (side < 0) return tracks(state, 0) && tracks(state, 1);
                if (point(15 + side) == null || point(11 + side) == null) return false;
                if (state == PoseQuery.State.LOW) return point(23 + side) != null;
                if (state == PoseQuery.State.WIDE) return point(12 - side) != null;
                return point(0) != null;
        }
    }

    private boolean footVisible(int side) {
        // The heel and toe, independently visible, also establish continuity of that same foot.
        return point(27 + side) != null || point(29 + side) != null && point(31 + side) != null;
    }

    boolean wristsMovedTo(PoseFrame next, int side, PoseQuery.State target) {
        if (!stableBackground(next)) return false;
        double scale = (torso + next.torso) / 2;
        for (int i = 0; i < 2; i++) {
            if (side >= 0 && i != side) continue;
            double[] start = point(15 + i), end = next.point(15 + i);
            if (start == null || end == null) return false;
            double travel;
            if (target == PoseQuery.State.WIDE) {
                double[] sh = next.point(11 + i), other = next.point(12 - i);
                if (sh == null || other == null) return false;
                travel = (end[0] - start[0]) * Math.signum(sh[0] - other[0]);
            } else {
                travel = (end[1] - start[1]) * (target == PoseQuery.State.ABOVE ? -1 : 1);
            }
            if (travel < .24 * scale) return false;
        }
        return true;
    }

    static boolean feetMovedWithHandsPlanted(List<PoseFrame> frames, int first, int last, boolean extending) {
        if (first < 0 || last - first < 2) return false;
        PoseFrame from = frames.get(first), to = frames.get(last), plank = extending ? to : from;
        double scale = (from.torso + to.torso) / 2;
        double dir = Math.signum(plank.hip[0] - plank.shoulder[0]) * (extending ? 1 : -1);
        boolean inMotion = false;
        for (int side = 0; side < 2; side++) {
            double[] hand = from.point(15 + side), foot = from.point(27 + side), endFoot = to.point(27 + side);
            if (hand == null || foot == null || endFoot == null || to.point(15 + side) == null) return false;
            double travel = (endFoot[0] - foot[0]) * dir;
            if (travel < .80 * scale) return false;
            for (int i = first + 1; i <= last; i++) {
                PoseFrame current = frames.get(i);
                double[] wrist = current.point(15 + side);
                if (wrist != null && distance(hand, wrist) > .45 * scale) return false;
                double[] ankle = current.point(27 + side);
                if (ankle != null && i < last) {
                    double progress = (ankle[0] - foot[0]) * dir / travel;
                    if (progress > .12 && progress < .88) inMotion = true;
                }
            }
        }
        if (!inMotion) return false;
        for (int i = first + 1; i <= last; i++) {
            PoseFrame current = frames.get(i);
            if (current.point(15) == null && current.point(16) == null) return false;
            if (!from.stableBackground(current)) return false;
        }
        return true;
    }

    /** Compare textured borders outside the central action for a stationary ground reference. */
    private boolean stableBackground(PoseFrame other) {
        if (background == null || other.background == null) return true; // Fixed-coordinate landmark test input.
        int textured = 0, steady = 0;
        for (int y = 0; y < 10; y++) for (int x = 0; x < 15; x++) {
            if (y >= 2 && y < 8 && x >= 3 && x < 12) continue;
            int i = 16 * y + x;
            if (colorDifference(background[i], background[i + 1]) < 24) continue;
            textured++;
            if (colorDifference(background[i], other.background[i]) < 35 &&
                    colorDifference(background[i + 1], other.background[i + 1]) < 35) steady++;
        }
        return textured >= 4 && 4 * steady >= 3 * textured;
    }

    private static int colorDifference(int a, int b) {
        int r = Math.abs((a >> 16 & 255) - (b >> 16 & 255));
        int g = Math.abs((a >> 8 & 255) - (b >> 8 & 255));
        int blue = Math.abs((a & 255) - (b & 255));
        return Math.max(r, Math.max(g, blue));
    }

    int observe(PoseQuery.State state, int side) {
        if (!tracked()) return UNKNOWN;
        double vertical = (hip[1] - shoulder[1]) / torso;
        switch (state) {
            case UPRIGHT:
                if (vertical < .6) return NO;
                return either(standingLeg(0, vertical), standingLeg(1, vertical));
            case BRACED:
            case TUCKED:
            case PLANK:
                if (state == PoseQuery.State.PLANK && Math.abs(vertical) > .65) return NO;
                double[] ground = middle(27);
                if (ground == null) return UNKNOWN;
                int hands = both(braced(0, ground), braced(1, ground));
                if (state == PoseQuery.State.BRACED) return hands;
                int legs = both(legPosition(state, 0), legPosition(state, 1));
                return both(hands, legs);
            default:
                if (side < 0) return both(arm(state, 0), arm(state, 1));
                return arm(state, side);
        }
    }

    private int arm(PoseQuery.State s, int side) {
        double[] wrist = point(15 + side), sh = point(11 + side);
        if (wrist == null || sh == null) return UNKNOWN;
        if (s == PoseQuery.State.ABOVE || s == PoseQuery.State.BELOW_HEAD) {
            double[] nose = point(0);
            if (nose == null) return UNKNOWN;
            double above = (nose[1] - wrist[1]) / torso;
            if (s == PoseQuery.State.ABOVE) return threshold(above, .16, -.05);
            return threshold(-above, .15, -.12);
        }
        double drop = (wrist[1] - sh[1]) / torso;
        double reach = Math.abs(wrist[0] - sh[0]) / torso;
        if (s == PoseQuery.State.LOW) {
            double[] h = point(23 + side);
            if (h == null) return UNKNOWN;
            double along = ((wrist[0] - sh[0]) * (hip[0] - shoulder[0])
                    + (wrist[1] - sh[1]) * (hip[1] - shoulder[1])) / (torso * torso);
            double gap = distance(wrist, h) / torso;
            if (along < .32 || gap > 1.05) return NO;
            return along >= .65 && gap <= .75 ? YES : UNKNOWN;
        }
        double[] other = point(12 - side);
        if (other == null) return UNKNOWN;
        double shoulderWidth = Math.abs(sh[0] - other[0]) / torso;
        if (shoulderWidth < .30) return UNKNOWN; // The side view does not establish lateral extension.
        double outward = (wrist[0] - sh[0]) * Math.signum(sh[0] - other[0]) / torso;
        if (outward < .35 || Math.abs(drop) > .55) return NO;
        return outward >= .75 && Math.abs(drop) <= .30 ? YES : UNKNOWN;
    }

    private int standingLeg(int side, double vertical) {
        double[] h = point(23 + side), k = point(25 + side), a = point(27 + side);
        if (h == null || k == null || a == null) return UNKNOWN;
        double drop = (a[1] - h[1]) / torso;
        if (drop < .78) return NO;
        return vertical >= .76 && drop >= 1.20 && angle(h, k, a) > 148 ? YES : UNKNOWN;
    }

    private int braced(int side, double[] ground) {
        double[] wrist = point(15 + side), sh = point(11 + side);
        if (wrist == null || sh == null) return UNKNOWN;
        double height = Math.abs(wrist[1] - ground[1]) / torso;
        double support = (wrist[1] - sh[1]) / torso;
        double offset = Math.abs(wrist[0] - sh[0]) / torso;
        if (height > .72 || support < .25 || offset > 1.25) return NO;
        return height <= .46 && support >= .55 && offset < .92 ? YES : UNKNOWN;
    }

    private int legPosition(PoseQuery.State state, int side) {
        double[] a = point(27 + side), h = point(23 + side), w = point(15 + side);
        if (a == null || h == null || w == null) return UNKNOWN;
        if (state == PoseQuery.State.TUCKED) {
            double span = Math.abs(a[0] - w[0]) / torso;
            return span <= 1.00 ? YES : span > 1.55 ? NO : UNKNOWN;
        }
        double rear = (a[0] - h[0]) * Math.signum(hip[0] - shoulder[0]) / torso;
        if (rear < .70 || Math.abs(hip[1] - shoulder[1]) > .45 * torso) return NO;
        double[] knee = point(25 + side);
        if (knee != null && angle(h, knee, a) < 145) return NO;
        // Projected hip-to-ankle reach and body line qualify the visible leg even when its knee overlaps.
        double deviation = Math.abs((a[1] - h[1]) / torso - rear * (hip[1] - shoulder[1])
                / Math.abs(hip[0] - shoulder[0]));
        return rear >= 1.35 && deviation < .63 && distance(w, a) > 2.0 * torso ? YES : UNKNOWN;
    }

    private double[] point(int index) {
        return p == null || index >= p.length ? null : p[index];
    }

    private double[] middle(int first) {
        double[] a = point(first), b = point(first + 1);
        if (a == null) return b;
        if (b == null) return a;
        return new double[]{(a[0] + b[0]) / 2, (a[1] + b[1]) / 2};
    }

    private static int threshold(double value, double yes, double no) {
        return value >= yes ? YES : value <= no ? NO : UNKNOWN;
    }

    private static int both(int a, int b) {
        return a == NO || b == NO ? NO : a == YES && b == YES ? YES : UNKNOWN;
    }

    private static int either(int a, int b) {
        return a == YES || b == YES ? YES : a == NO && b == NO ? NO : UNKNOWN;
    }

    private static double distance(double[] a, double[] b) {
        return Math.hypot(a[0] - b[0], a[1] - b[1]);
    }

    private static double angle(double[] a, double[] b, double[] c) {
        double norm = distance(a, b) * distance(b, c);
        if (norm < .00001) return 0;
        double cos = ((a[0] - b[0]) * (c[0] - b[0]) + (a[1] - b[1]) * (c[1] - b[1])) / norm;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
    }
}
