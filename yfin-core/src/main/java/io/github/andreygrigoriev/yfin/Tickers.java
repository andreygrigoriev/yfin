package io.github.andreygrigoriev.yfin;

import io.github.andreygrigoriev.yfin.exception.YFDownloadException;
import io.github.andreygrigoriev.yfin.exception.YFRateLimitException;
import io.github.andreygrigoriev.yfin.exception.YFTickersException;
import io.github.andreygrigoriev.yfin.exception.YFTransportException;
import io.github.andreygrigoriev.yfin.exception.YFinanceException;
import io.github.andreygrigoriev.yfin.model.Calendar;
import io.github.andreygrigoriev.yfin.model.NewsItem;
import io.github.andreygrigoriev.yfin.model.PriceHistory;
import io.github.andreygrigoriev.yfin.model.TickerInfo;
import io.github.andreygrigoriev.yfin.request.HistoryRequest;
import io.github.andreygrigoriev.yfin.request.Period;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * A fixed group of {@link Ticker}s, created by {@link YFinance#tickers(java.util.Collection)}.
 * Symbols are normalized and deduplicated; iteration follows input order. Holds no data.
 */
public final class Tickers {

    private final YFinance client;
    private final SequencedSet<String> symbols;
    private final Map<String, Ticker> tickers;

    Tickers(YFinance client, SequencedSet<String> symbols) {
        this.client = Objects.requireNonNull(client, "client");
        this.symbols = Objects.requireNonNull(symbols, "symbols");
        Map<String, Ticker> map = new LinkedHashMap<>();
        symbols.forEach(s -> map.put(s, new Ticker(client, s)));
        this.tickers = Collections.unmodifiableMap(map);
    }

    /** The normalized symbols, in input order. */
    public SequencedSet<String> symbols() {
        return symbols;
    }

    /** Ticker per normalized symbol, in input order. */
    public Map<String, Ticker> tickers() {
        return tickers;
    }

    /**
     * The ticker for {@code symbol} (normalized before lookup).
     *
     * @throws IllegalArgumentException when {@code symbol} is not part of this group
     */
    public Ticker ticker(String symbol) {
        Ticker t = tickers.get(YFinance.normalizeSymbol(symbol));
        if (t == null) {
            throw new IllegalArgumentException("not in this group: " + symbol + "; symbols: " + symbols);
        }
        return t;
    }

    /**
     * Price history of every symbol, via {@link YFinance#download(java.util.Collection,
     * HistoryRequest)}.
     *
     * @throws YFDownloadException when at least one symbol failed
     */
    public Map<String, PriceHistory> history(HistoryRequest request) {
        Objects.requireNonNull(request, "request");
        return client.download(symbols, request);
    }

    /** Daily price history over {@code period} of every symbol. */
    public Map<String, PriceHistory> history(Period period) {
        return history(HistoryRequest.of(period));
    }

    /** Daily price history of the last month of every symbol. */
    public Map<String, PriceHistory> history() {
        return history(HistoryRequest.builder().build());
    }

    /**
     * {@link Ticker#news()} of every symbol, in symbol order (yfinance {@code Tickers.news}); one
     * request per symbol, made one after another. A failure for any symbol propagates.
     */
    public Map<String, List<NewsItem>> news() {
        Map<String, List<NewsItem>> out = new LinkedHashMap<>();
        tickers.forEach((symbol, ticker) -> out.put(symbol, ticker.news()));
        return Collections.unmodifiableMap(out);
    }

    /**
     * {@link Ticker#info()} of every symbol, in symbol order (yfinance 1.8.0 {@code Tickers.info});
     * fetched concurrently, bounded by the client's request limiter.
     *
     * <p>Strict, like {@link YFinance#download(java.util.Collection, HistoryRequest)}: waits for
     * every symbol, then throws if any failed. Once Yahoo rate-limits a request, symbols not yet
     * started are skipped and fail with {@link YFRateLimitException}, because more requests would
     * only extend the block.
     *
     * @throws YFTickersException when at least one symbol failed; it carries the infos that
     *     succeeded
     * @throws YFTransportException when interrupted while waiting
     */
    public Map<String, TickerInfo> info() {
        return fetchAll("info", Ticker::info);
    }

    /**
     * {@link Ticker#calendar()} of every symbol, in symbol order (yfinance 1.8.0 {@code
     * Tickers.calendar}); empty for a symbol without a calendar. Fetched and failing like {@link
     * #info()}.
     *
     * @throws YFTickersException when at least one symbol failed; it carries the calendars that
     *     succeeded
     * @throws YFTransportException when interrupted while waiting
     */
    public Map<String, Optional<Calendar>> calendar() {
        return fetchAll("calendar", Ticker::calendar);
    }

    private <T> Map<String, T> fetchAll(String what, Function<Ticker, T> fetch) {
        Map<String, Future<T>> futures = new LinkedHashMap<>();
        Map<String, T> results = new LinkedHashMap<>();
        Map<String, YFinanceException> failures = new LinkedHashMap<>();
        AtomicBoolean rateLimited = new AtomicBoolean();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            tickers.forEach((symbol, ticker) -> futures.put(symbol, executor.submit(() -> {
                if (rateLimited.get()) {
                    throw new YFRateLimitException(symbol + ": skipped because Yahoo rate-limited an earlier request");
                }
                try {
                    return fetch.apply(ticker);
                } catch (YFRateLimitException e) {
                    rateLimited.set(true);
                    throw e;
                }
            })));
            for (var entry : futures.entrySet()) {
                String symbol = entry.getKey();
                try {
                    results.put(symbol, entry.getValue().get());
                } catch (ExecutionException e) {
                    failures.put(
                            symbol,
                            switch (e.getCause()) {
                                case YFinanceException yf -> yf;
                                case Error err -> throw err;
                                case Throwable t -> new YFinanceException(what + " failed for " + symbol + ": " + t, t);
                            });
                } catch (InterruptedException e) {
                    executor.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new YFTransportException("interrupted while fetching " + what + " of " + symbols, e);
                }
            }
        }
        if (!failures.isEmpty()) {
            throw new YFTickersException(what, failures, results);
        }
        return Collections.unmodifiableMap(results);
    }

    @Override
    public String toString() {
        return "Tickers" + symbols;
    }
}
