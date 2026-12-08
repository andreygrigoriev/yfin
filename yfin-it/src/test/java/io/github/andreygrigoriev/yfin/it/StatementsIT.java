package io.github.andreygrigoriev.yfin.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import io.github.andreygrigoriev.yfin.Ticker;
import io.github.andreygrigoriev.yfin.YFinance;
import io.github.andreygrigoriev.yfin.model.FinancialStatement;
import io.github.andreygrigoriev.yfin.model.LineItem;
import io.github.andreygrigoriev.yfin.model.ValuationMeasures;
import io.github.andreygrigoriev.yfin.request.Frequency;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StatementsIT {

    private static YFinance yf;

    @BeforeAll
    static void setUp() {
        yf = LiveClients.create();
    }

    @AfterAll
    static void tearDown() {
        yf.close();
    }

    @Test
    void annualIncomeStatement() {
        FinancialStatement s = yf.ticker("AAPL").incomeStatement(Frequency.ANNUAL);

        assertThat(s.periods()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(s.periods()).isSortedAccordingTo((a, b) -> b.compareTo(a));
        // Yahoo stopped serving TotalRevenue (OperatingRevenue still comes); NetIncome is stable.
        assertThat(s.get(LineItem.NET_INCOME)).isNotEmpty();
        assertThat(s.value(LineItem.NET_INCOME, s.periods().getFirst())).isGreaterThan(1e10);
    }

    @Test
    void quarterlyBalanceSheetAndTrailingCashFlow() {
        Ticker t = yf.ticker("MSFT");

        FinancialStatement balance = t.balanceSheet(Frequency.QUARTERLY);
        assertThat(balance.periods()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(balance.get(LineItem.TOTAL_ASSETS)).isNotEmpty();

        FinancialStatement cash = t.cashFlow(Frequency.TRAILING);
        assertThat(cash.get(LineItem.OPERATING_CASH_FLOW)).isNotEmpty();
    }

    @Test
    void valuationMeasures() {
        ValuationMeasures v = yf.ticker("AAPL").valuationMeasures();

        assertThat(v.periods()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(v.get("PeRatio")).isNotEmpty();
        assertThat(yf.ticker("SPY").valuationMeasures().isEmpty()).isTrue();
        // Yahoo's trailing* valuation series are intermittently empty; skip rather than fail.
        assumeThat(v.current("MarketCap")).as("trailingMarketCap from Yahoo").isNotNaN();
        assertThat(v.current("MarketCap")).isGreaterThan(1e11);
    }

    @Test
    void sharesHistory() {
        assertThat(yf.ticker("AAPL").sharesFull())
                .isNotEmpty()
                .allSatisfy(s -> assertThat(s.shares()).isPositive());
    }
}
