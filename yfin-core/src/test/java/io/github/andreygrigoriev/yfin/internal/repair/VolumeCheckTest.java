package io.github.andreygrigoriev.yfin.internal.repair;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.andreygrigoriev.yfin.internal.repair.SuddenChange.Range;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic volume series for yfinance 1.8.0's volume confirmation of whole-row price shifts. */
class VolumeCheckTest {

    /** 30 rows newest first: a range of the 15 oldest rows, signalled as a price rise at its start. */
    private static final List<Range> OLDEST_15 = List.of(new Range(15, 30, true));

    @Test
    void denoiseFillsZerosThenTakesCentredMedians() {
        // backward fill gives [5, 5, 7, 7, 3]; windows of 5 rows clipped at the edges
        assertThat(VolumeCheck.denoise(new double[] {0, 5, 0, 7, 3})).containsExactly(5, 6, 5, 6, 7);
        // trailing zeros have nothing after them, so are filled forward
        assertThat(VolumeCheck.denoise(new double[] {4, 0, 0})).containsExactly(4, 4, 4);
        assertThat(VolumeCheck.denoise(new double[0])).isEmpty();
    }

    @Test
    void splitConfirmedByInverseVolumeShift() {
        // before a missed split, prices are too high and volume too low
        double[] vol = series(1000, 100);

        assertThat(VolumeCheck.confirmed(vol, OLDEST_15, up(15), new boolean[30], 2.0, false))
                .isEqualTo(OLDEST_15);
    }

    @Test
    void splitRejectedWhenVolumeDoesNotShift() {
        double[] vol = series(1000, 1000);

        assertThat(VolumeCheck.confirmed(vol, OLDEST_15, up(15), new boolean[30], 2.0, false))
                .isEmpty();
    }

    @Test
    void splitConfirmedByLargeMeanShiftWhenRatioIsUnclear() {
        // volume ratio 0.9 is within the threshold, but the shift is ~100 standard deviations
        double[] vol = series(1100, 990);

        assertThat(VolumeCheck.confirmed(vol, OLDEST_15, up(15), new boolean[30], 2.0, false))
                .isEqualTo(OLDEST_15);
    }

    @Test
    void unitSwitchRejectedByInverseVolumeShift() {
        // a currency unit switch leaves volume alone, so an inverse shift means a split instead
        assertThat(VolumeCheck.confirmed(series(1000, 100), OLDEST_15, up(15), new boolean[30], 2.0, true))
                .isEmpty();
        assertThat(VolumeCheck.confirmed(series(1000, 1000), OLDEST_15, up(15), new boolean[30], 2.0, true))
                .isEqualTo(OLDEST_15);
    }

    @Test
    void rangeWithoutVolumeIsKept() {
        double[] vol = new double[30];

        assertThat(VolumeCheck.confirmed(vol, OLDEST_15, up(15), new boolean[30], 2.0, false))
                .isEqualTo(OLDEST_15);
    }

    /** 30 rows newest first: 15 at {@code newer}, then 15 at {@code older}, each with a little noise. */
    private static double[] series(double newer, double older) {
        double[] vol = new double[30];
        for (int i = 0; i < 30; i++) {
            vol[i] = (i < 15 ? newer : older) + (i * 7 % 11) - 5;
        }
        return vol;
    }

    private static boolean[] up(int row) {
        boolean[] up = new boolean[30];
        up[row] = true;
        return up;
    }
}
