package io.github.andreygrigoriev.yfin.internal.repair;

import io.github.andreygrigoriev.yfin.internal.repair.SuddenChange.Range;
import io.github.andreygrigoriev.yfin.request.Interval;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Confirms whole-row price shifts with volume (yfinance 1.8.0's {@code
 * _estimate_volume_shift_threshold} and {@code _reconcile_price_shifts_with_volume}). A missing
 * split adjustment scales volume inversely to price; a currency unit switch leaves volume alone.
 * Arrays are sorted newest first, like {@link SuddenChange}.
 */
final class VolumeCheck {

    /** Rows of volume wanted on each side of a range before comparing. */
    private static final int MIN_SAMPLES = 10;
    /** Without a clear volume ratio, a split is still confirmed by a mean shift this many SDs wide. */
    private static final double SPLIT_SD_MULTIPLE = 15;

    private VolumeCheck() {}

    /**
     * The volume-change ratio a range must exceed, from the price signals before any screening:
     * they delimit the blocks volume is denoised in.
     */
    static double threshold(
            double[] vol, boolean[] up, boolean[] down, double splitMax, Interval interval, boolean notDaily) {
        int n = vol.length;
        List<Integer> signals = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (up[i] || down[i]) {
                signals.add(i);
            }
        }
        // yfinance denoises into an integer array, so the medians are truncated
        double[] denoised = new double[n];
        int first = signals.isEmpty() ? n : signals.getFirst();
        denoiseInto(vol, 0, first, denoised);
        for (int i = 0; i < signals.size(); i++) {
            int to = i == signals.size() - 1 ? n : signals.get(i + 1);
            denoiseInto(vol, signals.get(i), to, denoised);
        }
        double[] change = new double[n];
        if (n > 0) {
            change[0] = 1.0;
        }
        for (int i = 1; i < n; i++) {
            change[i] = denoised[i - 1] == 0 ? 1.0 : denoised[i] / denoised[i - 1];
        }
        double sdPct = SuddenChange.iqrSdPct(change);
        double largest = SuddenChange.scaleForInterval(5 * sdPct, interval, notDaily);
        // the change is of windowed medians, so the threshold is relaxed
        return 1 + (splitMax - 1 + largest) * 0.2;
    }

    private static void denoiseInto(double[] vol, int from, int to, double[] out) {
        double[] d = denoise(Arrays.copyOfRange(vol, from, to));
        for (int i = 0; i < d.length; i++) {
            out[from + i] = (long) d[i];
        }
    }

    /**
     * The ranges whose volume confirms them, newest-first row positions {@code [from, to)}. Ranges
     * are checked from the last; a rejected range no longer lends its volume to its neighbours.
     */
    static List<Range> confirmed(
            double[] vol, List<Range> input, boolean[] up, boolean[] down, double threshold, boolean unitSwitch) {
        List<Range> ranges = new ArrayList<>(input);
        for (int i = ranges.size() - 1; i >= 0; i--) {
            Range r = ranges.get(i);
            double[] during = slice(vol, r.from(), r.to());
            double[] outside = new double[0];
            if (i == 0 && r.from() > 0) {
                outside = slice(vol, Math.max(0, r.from() - MIN_SAMPLES), r.from());
            } else if (i == ranges.size() - 1 && r.to() < vol.length) {
                outside = slice(vol, r.to(), Math.min(r.to() + MIN_SAMPLES, vol.length));
            }
            // short ranges borrow volume from neighbouring ranges and the gaps between them
            int steps = ranges.size();
            for (int step = 1; step < steps; step++) {
                if (positives(outside) > MIN_SAMPLES && positives(during) > MIN_SAMPLES) {
                    break;
                }
                int before = i - step;
                int after = i + step;
                if (before >= 0) {
                    Range r2 = ranges.get(before);
                    if (positives(during) < MIN_SAMPLES) {
                        during = concat(slice(vol, r2.from(), r2.to()), during);
                    }
                    if (positives(outside) < MIN_SAMPLES && before + 1 < ranges.size()) {
                        Range r2n = ranges.get(before + 1);
                        outside = concat(slice(vol, r2.to(), r2n.from()), outside);
                    }
                }
                if (after < ranges.size()) {
                    Range r3 = ranges.get(after);
                    if (positives(during) < MIN_SAMPLES) {
                        during = concat(slice(vol, r3.from(), r3.to()), during);
                    }
                    if (positives(outside) < MIN_SAMPLES && after - 1 >= 0) {
                        Range r3b = ranges.get(after - 1);
                        outside = concat(slice(vol, r3b.to(), r3.from()), outside);
                    }
                }
            }
            if (!confirms(
                    denoise(onlyPositive(during)),
                    denoise(onlyPositive(outside)),
                    up[r.from()],
                    down[r.from()],
                    threshold,
                    unitSwitch)) {
                ranges.remove(i);
            }
        }
        return ranges;
    }

    private static boolean confirms(
            double[] during, double[] outside, boolean up, boolean down, double threshold, boolean unitSwitch) {
        if (during.length == 0 || outside.length == 0) {
            return true; // no volume to check
        }
        double meanDuring = Stats.mean(during);
        double meanOutside = Stats.mean(outside);
        double ratio = meanDuring / meanOutside;
        boolean inverseShift = (ratio < 1.0 / threshold && up) || (ratio > threshold && down);
        if (unitSwitch) {
            return !inverseShift;
        }
        if (inverseShift) {
            return true;
        }
        // the volume ratio can be far from the split ratio, e.g. volume spiking after the split
        double sdMultiple = 1.0;
        if (during.length >= 4 && outside.length >= 4) {
            double diff = Math.abs(meanDuring - meanOutside);
            double a = diff / Stats.std(during, 0);
            double b = diff / Stats.std(outside, 0);
            sdMultiple = b > a ? b : a; // Python's max(a, b), NaN included
        }
        return sdMultiple > SPLIT_SD_MULTIPLE;
    }

    /**
     * yfinance's {@code _denoise_volume}: zeros filled from the next then the previous non-zero
     * value, then a centred median over at most nine rows (NaN padding ignored).
     */
    static double[] denoise(double[] vol) {
        int len = vol.length;
        if (len == 0) {
            return new double[0];
        }
        int w = Math.min(9, len);
        if ((w & 1) == 0) {
            w--;
        }
        int pad = w / 2;
        double[] filled = new double[len];
        int next = len - 1;
        for (int i = len - 1; i >= 0; i--) {
            next = Math.min(next, vol[i] != 0 ? i : len - 1);
            filled[i] = vol[next];
        }
        double[] v = new double[len];
        int prev = 0;
        for (int i = 0; i < len; i++) {
            prev = Math.max(prev, filled[i] != 0 ? i : 0);
            v[i] = filled[prev];
        }
        double[] out = new double[len];
        for (int i = 0; i < len; i++) {
            double[] window = Arrays.copyOfRange(v, Math.max(0, i - pad), Math.min(len, i + pad + 1));
            out[i] = Stats.median(
                    Arrays.stream(window).filter(x -> !Double.isNaN(x)).toArray());
        }
        return out;
    }

    private static double[] slice(double[] a, int from, int to) {
        int f = Math.max(0, Math.min(from, a.length));
        int t = Math.max(f, Math.min(to, a.length));
        return Arrays.copyOfRange(a, f, t);
    }

    private static double[] concat(double[] a, double[] b) {
        double[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static int positives(double[] a) {
        int c = 0;
        for (double x : a) {
            if (x > 0) {
                c++;
            }
        }
        return c;
    }

    private static double[] onlyPositive(double[] a) {
        return Arrays.stream(a).filter(x -> x > 0).toArray();
    }
}
