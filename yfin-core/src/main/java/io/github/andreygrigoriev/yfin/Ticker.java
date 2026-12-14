package io.github.andreygrigoriev.yfin;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.andreygrigoriev.yfin.internal.endpoint.chart.ChartEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.earnings.EarningsDatesEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.isin.IsinEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.news.NewsEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.options.OptionsEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.quote.QuoteEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.AnalystMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.CalendarMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.FundsMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.HoldersMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.InfoMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.QuoteSummaryEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.QuoteSummaryModule;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.SecFilingsMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.quotesummary.SustainabilityMapper;
import io.github.andreygrigoriev.yfin.internal.endpoint.shares.SharesEndpoint;
import io.github.andreygrigoriev.yfin.internal.endpoint.timeseries.StatementKeys;
import io.github.andreygrigoriev.yfin.internal.endpoint.timeseries.TimeseriesEndpoint;
import io.github.andreygrigoriev.yfin.internal.http.YahooJson;
import io.github.andreygrigoriev.yfin.model.Actions;
import io.github.andreygrigoriev.yfin.model.Calendar;
import io.github.andreygrigoriev.yfin.model.CapitalGain;
import io.github.andreygrigoriev.yfin.model.Dividend;
import io.github.andreygrigoriev.yfin.model.EarningsDate;
import io.github.andreygrigoriev.yfin.model.EarningsEstimate;
import io.github.andreygrigoriev.yfin.model.EarningsHistoryEntry;
import io.github.andreygrigoriev.yfin.model.EpsMethodology;
import io.github.andreygrigoriev.yfin.model.EpsRevisions;
import io.github.andreygrigoriev.yfin.model.EpsTrend;
import io.github.andreygrigoriev.yfin.model.FinancialStatement;
import io.github.andreygrigoriev.yfin.model.FundsData;
import io.github.andreygrigoriev.yfin.model.GrowthEstimate;
import io.github.andreygrigoriev.yfin.model.HistoryMetadata;
import io.github.andreygrigoriev.yfin.model.Holder;
import io.github.andreygrigoriev.yfin.model.InsiderPurchases;
import io.github.andreygrigoriev.yfin.model.InsiderRosterEntry;
import io.github.andreygrigoriev.yfin.model.InsiderTransaction;
import io.github.andreygrigoriev.yfin.model.MajorHolders;
import io.github.andreygrigoriev.yfin.model.NewsItem;
import io.github.andreygrigoriev.yfin.model.OptionChain;
import io.github.andreygrigoriev.yfin.model.PriceHistory;
import io.github.andreygrigoriev.yfin.model.PriceTargets;
import io.github.andreygrigoriev.yfin.model.Recommendation;
import io.github.andreygrigoriev.yfin.model.RevenueEstimate;
import io.github.andreygrigoriev.yfin.model.SecFiling;
import io.github.andreygrigoriev.yfin.model.SharesCount;
import io.github.andreygrigoriev.yfin.model.Split;
import io.github.andreygrigoriev.yfin.model.Sustainability;
import io.github.andreygrigoriev.yfin.model.TickerInfo;
import io.github.andreygrigoriev.yfin.model.UpgradeDowngrade;
import io.github.andreygrigoriev.yfin.model.ValuationMeasures;
import io.github.andreygrigoriev.yfin.request.Frequency;
import io.github.andreygrigoriev.yfin.request.HistoryRequest;
import io.github.andreygrigoriev.yfin.request.Interval;
import io.github.andreygrigoriev.yfin.request.NewsTab;
import io.github.andreygrigoriev.yfin.request.Period;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Data for one symbol. Obtained from {@link YFinance#ticker(String)}; cheap to create, makes no
 * request until a data method is called. Holds no data itself: every call fetches. Thread-safe.
 *
 * <p>Data methods throw {@link io.github.andreygrigoriev.yfin.exception.YFSymbolNotFoundException} for an
 * unknown or delisted symbol, and other {@link io.github.andreygrigoriev.yfin.exception.YFinanceException}s
 * for transport, rate-limit and parsing failures.
 */
public final class Ticker {

    /** Events request: never price-repaired, like yfinance's {@code get_dividends} and friends. */
    private static final HistoryRequest ALL_DAILY = HistoryRequest.builder()
            .period(Period.MAX)
            .interval(Interval.ONE_DAY)
            .prepost(true)
            .repair(false)
            .build();

    private static final HistoryRequest FAST_INFO_YEAR = HistoryRequest.builder()
            .period(Period.ONE_YEAR)
            .interval(Interval.ONE_DAY)
            .autoAdjust(false)
            .keepNa(true)
            .build();

    private static final HistoryRequest FAST_INFO_WEEK_HOURLY = HistoryRequest.builder()
            .period(Period.FIVE_DAYS)
            .interval(Interval.ONE_HOUR)
            .autoAdjust(false)
            .build();

    private final YFinance client;
    private final String symbol;

    Ticker(YFinance client, String symbol) {
        this.client = Objects.requireNonNull(client, "client");
        this.symbol = Objects.requireNonNull(symbol, "symbol");
    }

    /** The normalized (trimmed, upper-case) symbol. */
    public String symbol() {
        return symbol;
    }

    /** Price history for {@code request}. */
    public PriceHistory history(HistoryRequest request) {
        Objects.requireNonNull(request, "request");
        return chart().history(symbol, request);
    }

    /** Daily price history over {@code period}, other settings at their defaults. */
    public PriceHistory history(Period period) {
        return history(HistoryRequest.of(period));
    }

    /** Daily price history of the last month. */
    public PriceHistory history() {
        return history(HistoryRequest.builder().build());
    }

    /** All dividends, oldest first. */
    public List<Dividend> dividends() {
        return history(ALL_DAILY).dividends();
    }

    /** All stock splits, oldest first. */
    public List<Split> splits() {
        return history(ALL_DAILY).splits();
    }

    /** All capital gains distributions, oldest first; empty unless the symbol is a fund or ETF. */
    public List<CapitalGain> capitalGains() {
        return history(ALL_DAILY).capitalGains();
    }

    /** All dividends, splits and capital gains, from one request. */
    public Actions actions() {
        return history(ALL_DAILY).actions();
    }

    /** Chart metadata (exchange, timezone, latest regular-market quote, valid ranges). */
    public HistoryMetadata historyMetadata() {
        return chart().metadata(symbol);
    }

    /**
     * Everything Yahoo reports about the symbol (profile, valuation, key statistics, latest quote),
     * flattened like yfinance's {@code info}. Three requests: {@code quoteSummary}, {@code
     * /v7/finance/quote} and the fundamentals timeseries for the complementary {@code
     * trailingPegRatio}, which is skipped when {@code quoteSummary} has no data (as yfinance's
     * {@code _fetch_complementary} returns early then). Fields Yahoo has no data for are absent,
     * never an error.
     */
    public TickerInfo info() {
        Map<QuoteSummaryModule, JsonNode> modules = quoteSummaryEndpoint().fetch(symbol, InfoMapper.INFO_MODULES);
        JsonNode quote = quoteEndpoint().quote(symbol).orElse(null);
        Double peg =
                modules.isEmpty() ? null : timeseries().trailingPegRatio(symbol).orElse(null);
        return InfoMapper.map(symbol, modules, quote, peg);
    }

    /**
     * A lazily computed subset of {@link #info()}, like yfinance's {@code fast_info}: mostly from
     * one year of daily bars. Requests are made on first access to a value that needs them and at
     * most once per returned instance.
     */
    public FastInfo fastInfo() {
        return fastInfo(Clock.systemUTC());
    }

    /** {@link #fastInfo()} with a custom clock, for tests. */
    FastInfo fastInfo(Clock clock) {
        return new FastInfo(new FastInfo.Source() {
            @Override
            public PriceHistory yearDaily() {
                return history(FAST_INFO_YEAR);
            }

            @Override
            public PriceHistory weekHourly(boolean prepost) {
                return history(
                        FAST_INFO_WEEK_HOURLY.toBuilder().prepost(prepost).build());
            }

            @Override
            public Map<String, Object> quote() {
                return quoteEndpoint().quote(symbol).map(YahooJson::plainMap).orElse(Map.of());
            }

            @Override
            public Instant now() {
                return clock.instant();
            }

            @Override
            public String toString() {
                return symbol;
            }
        });
    }

    /** Ownership breakdown (insiders, institutions); empty when Yahoo has none, e.g. for an ETF. */
    public Optional<MajorHolders> majorHolders() {
        return HoldersMapper.majorHolders(module(QuoteSummaryModule.MAJOR_HOLDERS_BREAKDOWN));
    }

    /** Top institutional holders, as Yahoo orders them; empty when Yahoo has none. */
    public List<Holder> institutionalHolders() {
        return HoldersMapper.ownership(module(QuoteSummaryModule.INSTITUTION_OWNERSHIP));
    }

    /** Top mutual fund holders, as Yahoo orders them; empty when Yahoo has none. */
    public List<Holder> mutualFundHolders() {
        return HoldersMapper.ownership(module(QuoteSummaryModule.FUND_OWNERSHIP));
    }

    /** Recent insider transactions, newest first; empty when Yahoo has none. */
    public List<InsiderTransaction> insiderTransactions() {
        return HoldersMapper.insiderTransactions(module(QuoteSummaryModule.INSIDER_TRANSACTIONS));
    }

    /** Insider buying and selling over the last months; empty when Yahoo has none. */
    public Optional<InsiderPurchases> insiderPurchases() {
        return HoldersMapper.insiderPurchases(module(QuoteSummaryModule.NET_SHARE_PURCHASE_ACTIVITY));
    }

    /** Insiders and their current positions; empty when Yahoo has none. */
    public List<InsiderRosterEntry> insiderRosterHolders() {
        return HoldersMapper.insiderRoster(module(QuoteSummaryModule.INSIDER_HOLDERS));
    }

    /** Analyst rating counts per month, current month ({@code 0m}) first; empty when Yahoo has none. */
    public List<Recommendation> recommendations() {
        return AnalystMapper.recommendations(module(QuoteSummaryModule.RECOMMENDATION_TREND));
    }

    /** Same as {@link #recommendations()}, like yfinance's {@code recommendations_summary}. */
    public List<Recommendation> recommendationsSummary() {
        return recommendations();
    }

    /** Analyst rating changes, newest first; empty when Yahoo has none. */
    public List<UpgradeDowngrade> upgradesDowngrades() {
        return AnalystMapper.upgradesDowngrades(module(QuoteSummaryModule.UPGRADE_DOWNGRADE_HISTORY));
    }

    /** Analyst price targets and the current price; empty when Yahoo has none, e.g. for an ETF. */
    public Optional<PriceTargets> analystPriceTargets() {
        return AnalystMapper.priceTargets(module(QuoteSummaryModule.FINANCIAL_DATA));
    }

    /**
     * EPS estimates for the current and next quarter and fiscal year, in the ticker's default EPS
     * methodology; empty when Yahoo has none.
     */
    public List<EarningsEstimate> earningsEstimate() {
        return AnalystMapper.earningsEstimate(module(QuoteSummaryModule.EARNINGS_TREND), null);
    }

    /** {@link #earningsEstimate()} in the given EPS methodology. */
    public List<EarningsEstimate> earningsEstimate(EpsMethodology methodology) {
        return AnalystMapper.earningsEstimate(earningsTrend(methodology), methodology);
    }

    /** Revenue estimates for the current and next quarter and fiscal year; empty when Yahoo has none. */
    public List<RevenueEstimate> revenueEstimate() {
        return AnalystMapper.revenueEstimate(module(QuoteSummaryModule.EARNINGS_TREND));
    }

    /**
     * Reported versus estimated EPS for the last four quarters, oldest first, in the ticker's default
     * EPS methodology; empty when Yahoo has none.
     */
    public List<EarningsHistoryEntry> earningsHistory() {
        return AnalystMapper.earningsHistory(module(QuoteSummaryModule.EARNINGS_HISTORY), null);
    }

    /** {@link #earningsHistory()} in the given EPS methodology. */
    public List<EarningsHistoryEntry> earningsHistory(EpsMethodology methodology) {
        Objects.requireNonNull(methodology, "methodology");
        return AnalystMapper.earningsHistory(module(AnalystMapper.earningsHistoryModule(methodology)), methodology);
    }

    /**
     * How the mean EPS estimates moved over the last 90 days, in the ticker's default EPS
     * methodology; empty when Yahoo has none.
     */
    public List<EpsTrend> epsTrend() {
        return AnalystMapper.epsTrend(module(QuoteSummaryModule.EARNINGS_TREND), null);
    }

    /** {@link #epsTrend()} in the given EPS methodology. */
    public List<EpsTrend> epsTrend(EpsMethodology methodology) {
        return AnalystMapper.epsTrend(earningsTrend(methodology), methodology);
    }

    /**
     * Upward and downward EPS estimate revisions, in the ticker's default EPS methodology; empty when
     * Yahoo has none.
     */
    public List<EpsRevisions> epsRevisions() {
        return AnalystMapper.epsRevisions(module(QuoteSummaryModule.EARNINGS_TREND), null);
    }

    /** {@link #epsRevisions()} in the given EPS methodology. */
    public List<EpsRevisions> epsRevisions(EpsMethodology methodology) {
        return AnalystMapper.epsRevisions(earningsTrend(methodology), methodology);
    }

    /**
     * Expected growth of the symbol next to its industry, sector and index, per period; one
     * request. Empty when Yahoo has none.
     */
    public List<GrowthEstimate> growthEstimates() {
        return AnalystMapper.growthEstimates(quoteSummaryEndpoint().fetch(symbol, AnalystMapper.GROWTH_MODULES));
    }

    /** Next earnings date with estimate ranges, and dividend dates; empty when Yahoo has none. */
    public Optional<Calendar> calendar() {
        return CalendarMapper.calendar(module(QuoteSummaryModule.CALENDAR_EVENTS));
    }

    /** {@link #earningsDates(int)} with yfinance's default limit of 12. */
    public List<EarningsDate> earningsDates() {
        return earningsDates(12);
    }

    /**
     * Up to {@code limit} past and upcoming earnings announcements with EPS estimate, reported EPS
     * and surprise, newest (upcoming) first. Times are in the exchange timezone, which may take
     * one extra chart request when it is not cached. Empty when Yahoo has none, e.g. for an ETF.
     *
     * @throws IllegalArgumentException when {@code limit} is not in {@code 1..100} (Yahoo's cap)
     */
    public List<EarningsDate> earningsDates(int limit) {
        return new EarningsDatesEndpoint(client.session(), chart()::timezone).earningsDates(symbol, limit);
    }

    /**
     * Option expiration dates (yfinance {@code options}), nearest first. Empty when the symbol has
     * no listed options, including an unknown symbol.
     */
    public List<LocalDate> optionExpirations() {
        return new OptionsEndpoint(client.session()).expirations(symbol);
    }

    /**
     * Calls and puts of the nearest expiration (yfinance {@code option_chain()}); empty when the
     * symbol has no listed options.
     */
    public Optional<OptionChain> optionChain() {
        return new OptionsEndpoint(client.session()).nearest(symbol);
    }

    /**
     * Calls and puts expiring on {@code expiration} (yfinance {@code option_chain(date)}). One
     * request for the nearest expiration, two otherwise. Last trade times are in the exchange
     * timezone.
     *
     * @throws IllegalArgumentException when {@code expiration} is not one of {@link
     *     #optionExpirations()}; the message lists the valid dates
     */
    public OptionChain optionChain(LocalDate expiration) {
        Objects.requireNonNull(expiration, "expiration");
        return new OptionsEndpoint(client.session()).chain(symbol, expiration);
    }

    /** ESG risk scores; empty when Yahoo has none (currently the case for most symbols). */
    public Optional<Sustainability> sustainability() {
        return SustainabilityMapper.sustainability(module(QuoteSummaryModule.ESG_SCORES));
    }

    /**
     * Income statement (yfinance {@code income_stmt} / {@code financials}); {@link
     * Frequency#TRAILING} gives the latest trailing twelve months. Empty when Yahoo has no
     * fundamentals for the symbol, e.g. for an ETF.
     */
    public FinancialStatement incomeStatement(Frequency frequency) {
        return statement(StatementKeys.INCOME, frequency);
    }

    /**
     * Balance sheet. Empty when Yahoo has no fundamentals for the symbol.
     *
     * @throws IllegalArgumentException for {@link Frequency#TRAILING}, which Yahoo does not offer
     *     for the balance sheet
     */
    public FinancialStatement balanceSheet(Frequency frequency) {
        return statement(StatementKeys.BALANCE_SHEET, frequency);
    }

    /**
     * Cash flow statement; {@link Frequency#TRAILING} gives the latest trailing twelve months.
     * Empty when Yahoo has no fundamentals for the symbol.
     */
    public FinancialStatement cashFlow(Frequency frequency) {
        return statement(StatementKeys.CASH_FLOW, frequency);
    }

    /**
     * Valuation measures (market cap, enterprise value, P/E, PEG, P/S, P/B, EV/revenue,
     * EV/EBITDA) per {@code frequency} period plus the latest trailing value of each (yfinance
     * {@code get_valuation_measures}); one request. Unlike yfinance, every period Yahoo returns is
     * kept (yfinance caps at five by default). Empty when Yahoo has none, e.g. for an ETF.
     */
    public ValuationMeasures valuationMeasures(Frequency frequency) {
        Objects.requireNonNull(frequency, "frequency");
        return timeseries().valuationMeasures(symbol, frequency);
    }

    /** {@link #valuationMeasures(Frequency)} by quarter, like yfinance's {@code valuation}. */
    public ValuationMeasures valuationMeasures() {
        return valuationMeasures(Frequency.QUARTERLY);
    }

    /**
     * SEC filings, newest first (yfinance {@code sec_filings}); empty when Yahoo has none, e.g.
     * for an ETF or a non-US listing.
     */
    public List<SecFiling> secFilings() {
        return SecFilingsMapper.filings(module(QuoteSummaryModule.SEC_FILINGS));
    }

    /**
     * Profile, holdings and portfolio breakdown of an ETF or mutual fund (yfinance {@code
     * funds_data}); one request. Empty when the symbol is not a fund (yfinance raises "No Fund
     * data found").
     */
    public Optional<FundsData> fundsData() {
        return FundsMapper.fundsData(symbol, quoteSummaryEndpoint().fetch(symbol, FundsMapper.FUND_MODULES));
    }

    /** {@link #news(int, NewsTab)} with yfinance's defaults: 10 articles of {@link NewsTab#NEWS}. */
    public List<NewsItem> news() {
        return news(10, NewsTab.NEWS);
    }

    /**
     * Up to {@code count} news articles from {@code tab} (yfinance {@code get_news}), newest
     * first; empty when Yahoo has none. Falls back to the search endpoint's news when Yahoo's news
     * stream endpoint is unavailable, which has no press releases.
     *
     * @throws IllegalArgumentException when {@code count} is not positive
     */
    public List<NewsItem> news(int count, NewsTab tab) {
        Objects.requireNonNull(tab, "tab");
        return new NewsEndpoint(client.session()).news(symbol, count, tab);
    }

    /** {@link #sharesFull(LocalDate, LocalDate)} over the last 18 months. */
    public List<SharesCount> sharesFull() {
        return sharesFull(null, null);
    }

    /**
     * Shares outstanding as reported from {@code start} (inclusive) to {@code end} (exclusive),
     * oldest first (yfinance {@code get_shares_full}); Yahoo may report several counts per day.
     * Empty when Yahoo has none, e.g. for crypto or an ETF. May take one extra chart request for
     * the exchange timezone when it is not cached.
     *
     * @param start first day, or {@code null} for 548 days before {@code end}
     * @param end day after the last one, or {@code null} for today
     * @throws IllegalArgumentException when {@code start} is not before {@code end}
     */
    public List<SharesCount> sharesFull(@Nullable LocalDate start, @Nullable LocalDate end) {
        return new SharesEndpoint(client.session(), chart()::timezone).sharesFull(symbol, start, end);
    }

    /**
     * The ISIN (yfinance's experimental {@code isin}), looked up on Business Insider by the
     * symbol's short name and cached in the {@code isin} cache namespace. Empty for symbols that
     * are not equities or funds (containing {@code -} or {@code ^}), when the lookup finds none
     * (yfinance's {@code "-"}), or when Yahoo has no quote for the symbol. Like yfinance, the
     * lookup is heuristic and may pick the ISIN of a related listing.
     */
    public Optional<String> isin() {
        return new IsinEndpoint(
                        client.session(),
                        client.cache(),
                        s -> quoteEndpoint()
                                .quote(s)
                                .map(q -> Objects.requireNonNullElse(YahooJson.text(q.path("shortName")), s)))
                .isin(symbol);
    }

    YFinance client() {
        return client;
    }

    /** One {@code quoteSummary} module, or {@code null} when Yahoo has no data for it. */
    private @Nullable JsonNode module(QuoteSummaryModule module) {
        return quoteSummaryEndpoint().fetch(symbol, List.of(module)).get(module);
    }

    private @Nullable JsonNode earningsTrend(EpsMethodology methodology) {
        Objects.requireNonNull(methodology, "methodology");
        return module(AnalystMapper.earningsTrendModule(methodology));
    }

    private FinancialStatement statement(StatementKeys statement, Frequency frequency) {
        Objects.requireNonNull(frequency, "frequency");
        return timeseries().statement(symbol, statement, frequency);
    }

    private QuoteEndpoint quoteEndpoint() {
        return new QuoteEndpoint(client.session());
    }

    private QuoteSummaryEndpoint quoteSummaryEndpoint() {
        return new QuoteSummaryEndpoint(client.session());
    }

    private TimeseriesEndpoint timeseries() {
        return new TimeseriesEndpoint(client.session());
    }

    private ChartEndpoint chart() {
        return new ChartEndpoint(client.session(), client.cache(), client.repair());
    }

    @Override
    public String toString() {
        return "Ticker[" + symbol + "]";
    }
}
