package io.github.andreygrigoriev.yfin.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.abort;

import io.github.andreygrigoriev.yfin.YFinance;
import io.github.andreygrigoriev.yfin.exception.YFDataException;
import io.github.andreygrigoriev.yfin.model.NewsItem;
import io.github.andreygrigoriev.yfin.request.NewsTab;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class NewsIT {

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
    void tickerNews() {
        List<NewsItem> news = yf.ticker("AAPL").news();

        assertThat(news).isNotEmpty().hasSizeLessThanOrEqualTo(10).allSatisfy(n -> {
            assertThat(n.id()).isNotBlank();
            assertThat(n.title()).isNotBlank();
            assertThat(n.link()).isNotBlank();
            assertThat(n.publishTime()).isNotNull();
            assertThat(n.contentType()).isIn("STORY", "VIDEO", "OUTLINK");
        });
        assertThat(news).extracting(NewsItem::publishTime).isSortedAccordingTo(Comparator.reverseOrder());
    }

    @Test
    void manyArticlesPagePastUnservableItems() {
        // Yahoo answers AssetError for many items of a long page; news() requests more pages
        List<NewsItem> news = yf.ticker("AAPL").news(100, NewsTab.ALL);

        assertThat(news).hasSizeGreaterThan(10).hasSizeLessThanOrEqualTo(100);
        assertThat(news).extracting(NewsItem::id).doesNotHaveDuplicates();
    }

    @Test
    void pressReleases() {
        assertThat(yf.ticker("MSFT").news(5, NewsTab.PRESS_RELEASES)).hasSizeLessThanOrEqualTo(5);
    }

    @Test
    void isin() {
        // The lookup is Business Insider's suggest API, not Yahoo; it now answers 403/404.
        // Skip on its HTTP errors so the nightly tracks only Yahoo regressions.
        Optional<String> isin;
        try {
            isin = yf.ticker("AAPL").isin();
        } catch (YFDataException e) {
            abort("ISIN lookup service unavailable: " + e.getMessage());
            return;
        }
        assertThat(isin).contains("US0378331005");
    }
}
