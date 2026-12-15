package io.github.andreygrigoriev.yfin.internal.repair;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.andreygrigoriev.yfin.internal.repair.Frame.Col;
import io.github.andreygrigoriev.yfin.request.Interval;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class SuddenChangeTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void suspendedMidwayUnitErrorRepairedDespiteNanRows() {
        // 40 trading days; the newest 5 are suspended (no volume) at 100x prices, and two older
        // rows have no prices. The reverse scan must start at the latest active row of the table
        // without those NaN rows (yfinance 1.8.0 fixed this offset).
        int n = 40;
        ZonedDateTime[] times = new ZonedDateTime[n];
        LocalDate day = LocalDate.of(2026, 10, 19);
        for (int i = 0; i < n; i++) {
            times[i] = day.plusDays(i).atStartOfDay(NY);
        }
        Frame df = new Frame(times, false);
        for (int i = 0; i < n; i++) {
            boolean suspended = i >= n - 5;
            double price = (suspended ? 1000.0 : 10.0) * (1 + 0.001 * (i % 3));
            for (Col c : Frame.PRICES) {
                df.set(c, i, price);
            }
            df.set(Col.VOLUME, i, suspended ? 0 : 1000 + 10 * (i % 4));
        }
        for (int i : new int[] {5, 6}) {
            for (Col c : Frame.PRICES) {
                df.set(c, i, Double.NaN);
            }
        }
        RepairContext ctx = RepairContext.offline("TEST.L", NY, "GBp", CLOCK);

        Frame repaired = SuddenChange.fix(df, Interval.ONE_DAY, 100, true, false, false, ctx);

        for (int i = n - 5; i < n; i++) {
            assertThat(repaired.get(Col.CLOSE, i)).as("close of row %d", i).isLessThan(11.0);
            assertThat(repaired.repaired()[i]).isTrue();
        }
        assertThat(repaired.get(Col.CLOSE, 0)).isEqualTo(10.0);
    }
}
