package io.github.andreygrigoriev.yfin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.github.andreygrigoriev.yfin.exception.YFRateLimitException;
import io.github.andreygrigoriev.yfin.exception.YFSymbolNotFoundException;
import io.github.andreygrigoriev.yfin.exception.YFTickersException;
import io.github.andreygrigoriev.yfin.model.Calendar;
import io.github.andreygrigoriev.yfin.model.TickerInfo;
import io.github.andreygrigoriev.yfin.spi.Cache;
import io.github.andreygrigoriev.yfin.testing.FakeTransport;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link Tickers#info()} and {@link Tickers#calendar()} (yfinance 1.8.0). */
class TickersTest {

    private static final String QUOTE_SUMMARY = "/v10/finance/quoteSummary/";
    private static final String QUOTE = "/v7/finance/quote";
    private static final String TIMESERIES = "/ws/fundamentals-timeseries/v1/finance/timeseries/";

    private final FakeTransport fake = FakeTransport.create();
    private YFinance yf;

    @BeforeEach
    void setUp() {
        fake.onGet("").respond(404, "not found");
        fake.onGet("/v1/test/getcrumb").respond(200, "crumb1");
        yf = YFinance.builder()
                .transport(fake)
                .cache(Cache.none())
                .maxRetries(0)
                .build();
    }

    @AfterEach
    void tearDown() {
        yf.close();
    }

    private void serveInfo(String symbol, String fixture) {
        fake.onGet(QUOTE_SUMMARY + symbol).respondFixture("quoteSummary/" + fixture);
        fake.onGet(QUOTE).query("symbols", symbol).respondFixture("quote/" + fixture);
        fake.onGet(TIMESERIES + symbol).query("type", "trailingPegRatio").respondFixture("timeseries/peg/" + fixture);
    }

    private void serveNotFound(String symbol) {
        fake.onGet(QUOTE_SUMMARY + symbol).respondFixture(404, "quoteSummary/not-found.json");
    }

    @Test
    void infoPerSymbolInInputOrder() {
        serveInfo("SPY", "spy.json");
        serveInfo("AAPL", "aapl.json");

        Map<String, TickerInfo> info = yf.tickers("spy", "AAPL").info();

        assertThat(info.keySet()).containsExactly("SPY", "AAPL");
        assertThat(info.get("AAPL").longName()).isEqualTo("Apple Inc.");
        assertThat(info.get("SPY").quoteType()).isEqualTo("ETF");
    }

    @Test
    void calendarPerSymbolEmptyWithoutOne() {
        fake.onGet(QUOTE_SUMMARY + "AAPL").respondFixture("quoteSummary/analysis/aapl.json");
        // Yahoo answers 404 "No fundamentals data found" for an ETF
        fake.onGet(QUOTE_SUMMARY + "SPY").respondFixture(404, "quoteSummary/analysis/spy.json");

        Map<String, Optional<Calendar>> calendars = yf.tickers("AAPL", "SPY").calendar();

        assertThat(calendars.keySet()).containsExactly("AAPL", "SPY");
        assertThat(calendars.get("AAPL"))
                .hasValueSatisfying(c -> assertThat(c.earningsDates()).isNotEmpty());
        assertThat(calendars.get("SPY")).isEmpty();
    }

    @Test
    void failuresThrowWithPartialResults() {
        fake.onGet(QUOTE_SUMMARY + "AAPL").respondFixture("quoteSummary/analysis/aapl.json");
        serveNotFound("NOSUCHSYMBOLXYZ");

        Tickers group = yf.tickers("AAPL", "NOSUCHSYMBOLXYZ");
        YFTickersException e = catchThrowableOfType(YFTickersException.class, group::calendar);

        assertThat(e).hasMessageContaining("calendar failed for 1 of 2 symbols");
        assertThat(e.failures()).containsOnlyKeys("NOSUCHSYMBOLXYZ");
        assertThat(e.failures().get("NOSUCHSYMBOLXYZ")).isInstanceOf(YFSymbolNotFoundException.class);
        assertThat(e.partialResults()).containsOnlyKeys("AAPL");
        assertThat(e.partialResults().get("AAPL")).isInstanceOf(Optional.class);
        assertThat(e.getSuppressed()).hasSize(1);
    }

    @Test
    void rateLimitFailsEverySymbolNotFetched() {
        fake.onGet(QUOTE_SUMMARY + "AAPL").respond(429, "Too Many Requests");
        fake.onGet(QUOTE_SUMMARY + "MSFT").respond(429, "Too Many Requests");
        fake.onGet(QUOTE_SUMMARY + "NVDA").respond(429, "Too Many Requests");

        Tickers group = yf.tickers("AAPL", "MSFT", "NVDA");
        YFTickersException e = catchThrowableOfType(YFTickersException.class, group::calendar);

        // a symbol either got the 429 itself or was skipped after another one did
        assertThat(e.failures()).containsOnlyKeys("AAPL", "MSFT", "NVDA");
        assertThat(e.failures().values()).allSatisfy(f -> assertThat(f).isInstanceOf(YFRateLimitException.class));
        assertThat(e.partialResults()).isEmpty();
    }

    @Test
    void emptyGroupMakesNoRequest() {
        assertThat(yf.tickers(List.of()).info()).isEmpty();
        assertThat(fake.requests()).isEmpty();
    }
}
