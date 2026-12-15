package io.github.andreygrigoriev.yfin.internal.endpoint.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.andreygrigoriev.yfin.YFinance;
import io.github.andreygrigoriev.yfin.exception.YFDataException;
import io.github.andreygrigoriev.yfin.internal.http.YahooJson;
import io.github.andreygrigoriev.yfin.model.NewsItem;
import io.github.andreygrigoriev.yfin.request.NewsTab;
import io.github.andreygrigoriev.yfin.spi.Cache;
import io.github.andreygrigoriev.yfin.spi.HttpRequest;
import io.github.andreygrigoriev.yfin.testing.FakeTransport;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NewsEndpointTest {

    private static final String HOST = "nexus-finance-prod.media.yahoo.com";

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

    @Test
    void storiesFromTheGraphQlStream() {
        respond("news/aapl.json");

        List<NewsItem> news = yf.ticker("AAPL").news();

        assertThat(news).hasSize(10);
        NewsItem first = news.getFirst();
        assertThat(first.id()).isEqualTo("53733954-a2f6-3bf1-b2ca-733adb301bd9");
        assertThat(first.title()).isEqualTo("Is Now a Good Time to Buy Apple (AAPL) Stock?");
        assertThat(first.summary()).startsWith("Apple stock has made many people rich");
        assertThat(first.publisher()).isEqualTo("Motley Fool");
        assertThat(first.link())
                .isEqualTo("https://www.fool.com/investing/2026/12/14/is-now-a-good-time-to-buy-apple-aapl-stock/");
        assertThat(first.publishTime()).isEqualTo(Instant.parse("2026-12-14T14:35:02Z"));
        assertThat(first.contentType()).isEqualTo("STORY");
        assertThat(first.thumbnailUrl())
                .isEqualTo("https://media.zenfs.com/en/motleyfool.com/7d9c30a85adf4b0b120ec787680601ba.png");
        assertThat(first.relatedTickers()).containsExactly("AAPL", "NVDA");
        assertThat(first.raw()).containsEntry("__typename", "Story").containsKey("contentAttributes");
        assertThat(news.get(2).thumbnailUrl()).isNull();
        assertThat(news).extracting(NewsItem::publishTime).isSortedAccordingTo((a, b) -> b.compareTo(a));
    }

    @Test
    void requestIsYfinanceGraphQlQuery() {
        respond("news/aapl-press.json");

        List<NewsItem> news = yf.ticker("AAPL").news(10, NewsTab.PRESS_RELEASES);

        assertThat(news).hasSize(10);
        HttpRequest request = newsRequests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.header("x-yahoo-cg-client-name")).contains("finance");
        assertThat(request.header("Content-Type"))
                .hasValueSatisfying(v -> assertThat(v).contains("application/json"));
        JsonNode body = body(request);
        assertThat(body.path("operationName").asText()).isEqualTo("FinanceTickerListNews");
        assertThat(body.path("query").asText())
                .contains("financeTickerList")
                .contains("clickthroughUrl(cc: $clientContext)");
        JsonNode variables = body.path("variables");
        assertThat(variables.path("listInput").path("slug").asText())
                .isEqualTo("list=finance-US-en-US-ticker-pressrelease");
        assertThat(variables.path("gqlContext").get(0).path("listAlias").asText())
                .isEqualTo("list=finance-US-en-US-ticker-pressrelease");
        assertThat(variables
                        .path("listInput")
                        .path("queryVariables")
                        .path("tickerSymbol")
                        .toString())
                .isEqualTo("[\"AAPL\"]");
        assertThat(variables
                        .path("mlRecsInput")
                        .path("rankInput")
                        .path("financeQuoteNewsV2")
                        .path("aboutnessWeight")
                        .asInt(-1))
                .isZero();
        assertThat(variables.path("clientContext").path("lang").asText()).isEqualTo("en-US");
        assertThat(variables.path("mlRecsFirst").asInt()).isEqualTo(10);
        assertThat(variables.path("after").isNull()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"NEWS, news", "ALL, all", "PRESS_RELEASES, pressrelease"})
    void tabsMapToYahooListSlugs(NewsTab tab, String listName) {
        respond("news/unknown.json");

        yf.ticker("AAPL").news(5, tab);

        assertThat(tab.listName()).isEqualTo(listName);
        assertThat(body(newsRequests().getFirst())
                        .path("variables")
                        .path("listInput")
                        .path("slug")
                        .asText())
                .isEqualTo("list=finance-US-en-US-ticker-" + listName);
    }

    @Test
    void pagesPastAssetErrorsUntilCountIsReached() {
        // Page 1 holds 55 articles and 45 AssetErrors, so a second page of 45 is requested.
        fake.on("POST", "/")
                .host(HOST)
                .thenFixture("news/aapl-all-100-1.json")
                .thenFixture("news/aapl-all-100-2.json")
                .register();

        List<NewsItem> news = yf.ticker("AAPL").news(100, NewsTab.ALL);

        assertThat(news).hasSize(100);
        assertThat(news)
                .extracting(NewsItem::contentType)
                .containsOnly("STORY", "VIDEO")
                .contains("VIDEO");
        assertThat(news).extracting(NewsItem::id).doesNotHaveDuplicates();
        List<HttpRequest> requests = newsRequests();
        assertThat(requests).hasSize(2);
        JsonNode first = body(requests.get(0)).path("variables");
        JsonNode second = body(requests.get(1)).path("variables");
        assertThat(first.path("mlRecsFirst").asInt()).isEqualTo(100);
        assertThat(first.path("after").isNull()).isTrue();
        assertThat(second.path("mlRecsFirst").asInt()).isEqualTo(45);
        assertThat(second.path("after").asText())
                .isEqualTo("eyJzZXNzaW9uSWQiOiJmODgwNmZhNy1jN2YxLTQ4ZjEtYWUwMS0zY2Q5YTk3NTVmNWIiLCJpbmRleCI6MTAwfQ==");
    }

    @Test
    void repeatedCursorStopsPaging() {
        // The same page served twice repeats its cursor: requesting it again would loop forever.
        respond("news/aapl.json");

        assertThat(yf.ticker("AAPL").news(30, NewsTab.NEWS)).hasSize(20);
        assertThat(newsRequests()).hasSize(2);
    }

    @Test
    void outlinkUsesItsOwnUrlAndProvider() {
        // Synthetic: no Outlink item came back while recording. Shaped after yfinance's query.
        respond("news/outlink-synthetic.json");

        List<NewsItem> news = yf.ticker("AAPL").news(10, NewsTab.ALL);

        assertThat(news).singleElement().satisfies(item -> {
            assertThat(item.contentType()).isEqualTo("OUTLINK");
            assertThat(item.title()).isEqualTo("Apple supplier expands capacity");
            assertThat(item.link()).isEqualTo("https://www.example.com/apple-supplier");
            assertThat(item.publisher()).isEqualTo("Example Wire");
            assertThat(item.publishTime()).isEqualTo(Instant.parse("2026-12-14T09:00:00Z"));
            assertThat(item.thumbnailUrl()).isEqualTo("https://media.example.com/outlink.jpg");
            assertThat(item.summary()).isNull();
            assertThat(item.relatedTickers()).isEmpty();
        });
        assertThat(newsRequests()).hasSize(1);
    }

    @Test
    void unknownSymbolGivesEmptyList() {
        respond("news/unknown.json");

        assertThat(yf.ticker("ZZZZNOTREAL").news()).isEmpty();
        assertThat(newsRequests()).hasSize(1);
    }

    @Test
    void graphQlErrorThrows() {
        // Recorded from Yahoo with a malformed list slug.
        respond("news/graphql-error.json");

        assertThatThrownBy(() -> yf.ticker("AAPL").news())
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("NOT_FOUND");
    }

    @Test
    void yahooDownThrows() {
        fake.on("POST", "/")
                .host(HOST)
                .thenRespond(200, "<html><body>Will be right back...</body></html>")
                .register();

        assertThatThrownBy(() -> yf.ticker("AAPL").news())
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("down");
    }

    @Test
    void invalidJsonThrows() {
        fake.on("POST", "/").host(HOST).thenRespond(200, "<html>oops</html>").register();

        assertThatThrownBy(() -> yf.ticker("AAPL").news()).isInstanceOf(YFDataException.class);
    }

    @Test
    void edgesNotAListThrows() {
        JsonNode root = readJson("{\"data\":{\"lightyearList\":{\"main\":{\"edges\":{}}}}}");

        assertThatThrownBy(() -> NewsEndpoint.parsePage(root)).isInstanceOf(YFDataException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveCountRejectedWithoutRequest(int count) {
        assertThatThrownBy(() -> yf.ticker("AAPL").news(count, NewsTab.NEWS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(fake.requests()).isEmpty();
    }

    private void respond(String fixture) {
        fake.on("POST", "/").host(HOST).thenFixture(fixture).register();
    }

    private List<HttpRequest> newsRequests() {
        return fake.requests().stream()
                .filter(r -> HOST.equals(r.uri().getHost()))
                .toList();
    }

    private static JsonNode body(HttpRequest request) {
        return readJson(request.bodyAsString().orElseThrow());
    }

    private static JsonNode readJson(String json) {
        try {
            return YahooJson.mapper().readTree(json);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
