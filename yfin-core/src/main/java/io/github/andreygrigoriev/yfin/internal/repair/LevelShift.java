package io.github.andreygrigoriev.yfin.internal.repair;

import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.ADJ_CLOSE;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.CLOSE;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.HIGH;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.LOW;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.OPEN;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.SPLITS;
import static io.github.andreygrigoriev.yfin.internal.repair.Frame.Col.VOLUME;

import io.github.andreygrigoriev.yfin.exception.YFRateLimitException;
import io.github.andreygrigoriev.yfin.internal.repair.Frame.Col;
import io.github.andreygrigoriev.yfin.request.Interval;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * yfinance 1.8.0's {@code _fix_unexplained_level_shifts}. Yahoo sometimes applies a split-like
 * adjustment to all daily data before a date with no split near it: prices are Nx too big and
 * volume Nx too small, where N need not be a split ratio (SOXS before 2026-05-26 is 15x). Yahoo's
 * 1h data is not affected, so it measures N; the repair is then the bad-split one. A genuine crash
 * shows in the 1h data too and is left alone.
 */
final class LevelShift {

    private static final Logger LOG = LoggerFactory.getLogger(LevelShift.class);

    /** Smaller price changes are ignored. */
    private static final double MIN_CHANGE = 2.0;
    /** Rows each side of a shift that are analysed. */
    private static final int N_SIDE = 5;
    /** A shift must persist for this many rows. */
    private static final int MIN_SIDE = 3;
    /** Yahoo returns 1h data for the last 730 days only. */
    private static final Duration FINE_WINDOW = Duration.ofDays(729);
    /** 1d/1h ratios on one side of a shift may differ from their median by 5%. */
    private static final double RATIO_TOLERANCE = Math.log(1.05);

    private static final double GENUINE_LOW = 0.8;
    private static final double GENUINE_HIGH = 1.25;
    /** The measured ratio must be within 3% of a whole multiple. */
    private static final double CLEAN_RATIO = 0.03;

    private record Candidate(int idx, int i0, int i1) {}

    private LevelShift() {}

    static Frame fix(Frame input, Interval interval, RepairContext ctx) {
        if (input.isEmpty() || interval != Interval.ONE_DAY) {
            return input;
        }
        Frame df = input.inZone(ctx.zone()).sortedAscending();
        int[] active = Frame.where(activeRows(df));
        if (active.length < 2 * MIN_SIDE) {
            return df;
        }
        Frame df2 = df.rows(active);
        int n2 = df2.size();
        double[][] prices = ohlc(df2);
        boolean[] shifts = detect(df2);
        if (!Frame.any(shifts)) {
            return df;
        }
        int[] splitRows = splitPositions(df, df2);
        Instant now = ctx.clock().instant();
        Instant minDt = now.minus(FINE_WINDOW);

        var candidates = new ArrayList<Candidate>();
        for (int idx = n2 - 1; idx >= 0; idx--) {
            if (!shifts[idx] || idx < MIN_SIDE || n2 - idx < MIN_SIDE) {
                continue;
            }
            if (nearSplit(splitRows, idx)) {
                continue; // left to SplitRepair
            }
            int i0 = Math.max(0, idx - N_SIDE);
            if (df2.time(i0).toInstant().isBefore(minDt)) {
                LOG.debug(
                        "{}: possible level shift on {} but too old to check with 1h data",
                        ctx.symbol(),
                        df2.time(idx).toLocalDate());
                continue;
            }
            candidates.add(new Candidate(idx, i0, Math.min(n2, idx + N_SIDE)));
        }
        if (candidates.stream().noneMatch(c -> isShift(prices, c))) {
            return df;
        }

        Map<LocalDate, double[]> fine = fineDaily(ctx, now, minDt);
        if (fine == null) {
            return df;
        }

        for (Candidate c : candidates) {
            ZonedDateTime dtShift = df2.time(c.idx());
            if (!isShift(prices, c)) {
                continue; // an earlier repair removed it
            }
            Double mInt = measure(df2, prices, fine, c, ctx.symbol());
            if (mInt == null) {
                continue;
            }
            int before = repairedBefore(df, dtShift);
            Frame repaired = SuddenChange.fix(df, interval, mInt, false, true, false, ctx)
                    .sortedAscending();
            if (repairedBefore(repaired, dtShift) <= before) {
                LOG.debug(
                        "{}: possible level shift on {} but repair did not confirm it",
                        ctx.symbol(),
                        dtShift.toLocalDate());
                continue;
            }
            df = repaired;
            for (int i = 0; i < n2; i++) {
                int row = df.indexOf(df2.time(i));
                for (int j = 0; j < Frame.OHLC.length; j++) {
                    prices[i][j] = df.get(Frame.OHLC[j], row);
                }
            }
            String msg = mInt > 1 ? Math.round(mInt) + "x too high" : Math.round(1 / mInt) + "x too low";
            LOG.info(
                    "{}: corrected unexplained level shift on {}: prices before were {}",
                    ctx.symbol(),
                    dtShift.toLocalDate(),
                    msg);
        }
        return df;
    }

    /** Rows with every OHLC price positive (so not NaN) and volume positive. */
    private static boolean[] activeRows(Frame f) {
        boolean[] m = new boolean[f.size()];
        for (int i = 0; i < m.length; i++) {
            boolean ok = f.get(VOLUME, i) > 0;
            for (Col c : Frame.OHLC) {
                ok &= f.get(c, i) > 0;
            }
            m[i] = ok;
        }
        return m;
    }

    private static double[][] ohlc(Frame f) {
        double[][] p = new double[f.size()][Frame.OHLC.length];
        for (int i = 0; i < p.length; i++) {
            for (int j = 0; j < Frame.OHLC.length; j++) {
                p[i][j] = f.get(Frame.OHLC[j], i);
            }
        }
        return p;
    }

    /**
     * yfinance's {@code _detect_price_shifts} without a known change: rows whose median OHLC change
     * from the previous row, on dividend-adjusted prices, is above {@code 2} or below {@code 0.5}.
     * The rows have positive prices, so the zero handling of the general detector never applies.
     */
    static boolean[] detect(Frame f) {
        int n = f.size();
        boolean[] out = new boolean[n];
        for (int i = 1; i < n; i++) {
            double adjNow = f.get(ADJ_CLOSE, i) / f.get(CLOSE, i);
            double adjPrev = f.get(ADJ_CLOSE, i - 1) / f.get(CLOSE, i - 1);
            double[] change = new double[Frame.OHLC.length];
            for (int j = 0; j < change.length; j++) {
                Col c = Frame.OHLC[j];
                change[j] = (f.get(c, i) * adjNow) / (f.get(c, i - 1) * adjPrev);
            }
            double m = Stats.median(change);
            if (Double.isNaN(m)) {
                m = 1.0;
            }
            out[i] = m > MIN_CHANGE || m < 1.0 / MIN_CHANGE;
        }
        return out;
    }

    /** {@code df2.index.searchsorted(split dates)}: the first active row at or after each split. */
    private static int[] splitPositions(Frame df, Frame df2) {
        int[] splits = Frame.where(SuddenChange.nonZero(df.col(SPLITS)));
        int[] pos = new int[splits.length];
        for (int k = 0; k < splits.length; k++) {
            Instant t = df.time(splits[k]).toInstant();
            int p = 0;
            while (p < df2.size() && df2.time(p).toInstant().isBefore(t)) {
                p++;
            }
            pos[k] = p;
        }
        return pos;
    }

    private static boolean nearSplit(int[] splitRows, int idx) {
        for (int s : splitRows) {
            if (Math.abs(s - idx) <= N_SIDE) {
                return true;
            }
        }
        return false;
    }

    /** Whether the median close after the shift is 2x (or 0.5x) the median close before it. */
    private static boolean isShift(double[][] prices, Candidate c) {
        double after = Stats.median(closes(prices, c.idx(), c.i1()));
        double before = Stats.median(closes(prices, c.i0(), c.idx()));
        double shift = after / before;
        return !(1.0 / MIN_CHANGE < shift && shift < MIN_CHANGE);
    }

    private static double[] closes(double[][] prices, int from, int to) {
        double[] v = new double[to - from];
        for (int i = from; i < to; i++) {
            v[i - from] = prices[i][3];
        }
        return v;
    }

    /**
     * Fetches the 1h window once, unrepaired, and aggregates it per exchange-local day into OHLC;
     * {@code null} when there is no such data.
     */
    private static @Nullable Map<LocalDate, double[]> fineDaily(RepairContext ctx, Instant now, Instant minDt) {
        RepairContext.FinerHistory finer = ctx.finer();
        if (finer == null) {
            return null;
        }
        LocalDate start = minDt.atZone(ctx.zone()).toLocalDate();
        LocalDate end = now.atZone(ctx.zone()).toLocalDate().plusDays(1);
        Frame fine;
        try {
            fine = finer.fetch(Interval.ONE_HOUR, start, end, false, false, null);
        } catch (YFRateLimitException e) {
            throw e;
        } catch (RuntimeException e) {
            if (Reconstruct.isInterrupt(e)) {
                throw e;
            }
            LOG.debug("{}: fetching 1h data to check level shifts failed: {}", ctx.symbol(), e.toString());
            return null;
        }
        Frame sorted = fine.inZone(ctx.zone()).sortedAscending();
        var days = new TreeMap<LocalDate, double[]>();
        for (int i = 0; i < sorted.size(); i++) {
            double o = sorted.get(OPEN, i);
            double h = sorted.get(HIGH, i);
            double l = sorted.get(LOW, i);
            double c = sorted.get(CLOSE, i);
            if (!(o > 0 && h > 0 && l > 0 && c > 0)) {
                continue;
            }
            double[] d = days.get(sorted.time(i).toLocalDate());
            if (d == null) {
                days.put(sorted.time(i).toLocalDate(), new double[] {o, h, l, c});
            } else {
                d[1] = Math.max(d[1], h);
                d[2] = Math.min(d[2], l);
                d[3] = c;
            }
        }
        if (days.isEmpty()) {
            LOG.debug("{}: possible level shifts but no 1h data to check", ctx.symbol());
            return null;
        }
        return days;
    }

    /**
     * The whole multiple (or reciprocal) the 1d prices before the shift are off by, measured
     * against the 1h data; {@code null} when the data does not show a clean, unexplained shift.
     */
    private static @Nullable Double measure(
            Frame df2, double[][] prices, Map<LocalDate, double[]> fine, Candidate c, String symbol) {
        LocalDate day = df2.time(c.idx()).toLocalDate();
        double[] ratios = new double[c.i1() - c.i0()];
        Arrays.fill(ratios, Double.NaN);
        for (int i = c.i0(); i < c.i1(); i++) {
            double[] f = fine.get(df2.time(i).toLocalDate());
            if (f != null) {
                double[] r = new double[f.length];
                for (int j = 0; j < f.length; j++) {
                    r[j] = prices[i][j] / f[j];
                }
                ratios[i - c.i0()] = Stats.median(r);
            }
        }
        double[] before = finite(Arrays.copyOfRange(ratios, 0, c.idx() - c.i0()));
        double[] after = finite(Arrays.copyOfRange(ratios, c.idx() - c.i0(), ratios.length));
        if (before.length < 2 || after.length < 2) {
            LOG.debug("{}: possible level shift on {} but not enough 1h data to check", symbol, day);
            return null;
        }
        double rBefore = Stats.median(before);
        double rAfter = Stats.median(after);
        if (inconsistent(before, rBefore) || inconsistent(after, rAfter)) {
            LOG.debug(
                    "{}: possible level shift on {} but 1d/1h ratios inconsistent: {}",
                    symbol,
                    day,
                    Arrays.toString(ratios));
            return null;
        }
        double m = rBefore / rAfter;
        if (GENUINE_LOW < m && m < GENUINE_HIGH) {
            LOG.debug("{}: price change on {} also in 1h data, so is genuine", symbol, day);
            return null;
        }
        // Python's round() rounds half to even, as Math.rint does
        double mInt = m > 1 ? Math.rint(m) : 1.0 / Math.rint(1.0 / m);
        if (Math.abs(m / mInt - 1) > CLEAN_RATIO) {
            LOG.debug("{}: possible level shift on {} but ratio {} not clean", symbol, day, m);
            return null;
        }
        return mInt;
    }

    private static double[] finite(double[] v) {
        return Arrays.stream(v).filter(x -> !Double.isNaN(x)).toArray();
    }

    private static boolean inconsistent(double[] ratios, double median) {
        for (double r : ratios) {
            if (Math.abs(Math.log(r / median)) > RATIO_TOLERANCE) {
                return true;
            }
        }
        return false;
    }

    private static int repairedBefore(Frame f, ZonedDateTime t) {
        int count = 0;
        for (int i = 0; i < f.size(); i++) {
            if (f.repaired()[i] && f.time(i).isBefore(t)) {
                count++;
            }
        }
        return count;
    }
}
