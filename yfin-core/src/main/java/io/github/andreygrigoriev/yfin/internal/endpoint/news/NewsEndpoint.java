package io.github.andreygrigoriev.yfin.internal.endpoint.news;

import static io.github.andreygrigoriev.yfin.internal.http.YahooJson.plainMap;
import static io.github.andreygrigoriev.yfin.internal.http.YahooJson.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.andreygrigoriev.yfin.exception.YFDataException;
import io.github.andreygrigoriev.yfin.internal.http.YahooJson;
import io.github.andreygrigoriev.yfin.internal.http.YahooSession;
import io.github.andreygrigoriev.yfin.model.NewsItem;
import io.github.andreygrigoriev.yfin.request.NewsTab;
import io.github.andreygrigoriev.yfin.spi.HttpRequest;
import io.github.andreygrigoriev.yfin.spi.HttpResponse;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * News of one symbol, from the GraphQL request behind {@code finance.yahoo.com/quote/<symbol>/news/}
 * ({@code POST https://nexus-finance-prod.media.yahoo.com/}, operation {@code
 * FinanceTickerListNews}), as yfinance 1.8.0 makes it after Yahoo retired {@code /xhr/ncp}.
 *
 * <p>Articles come newest first. Yahoo answers {@code AssetError} for items it cannot serve; those
 * are skipped, and further pages are requested until {@code count} articles are collected or the
 * stream ends.
 */
public final class NewsEndpoint {

    private static final Logger LOG = LoggerFactory.getLogger(NewsEndpoint.class);

    static final URI URL = URI.create("https://nexus-finance-prod.media.yahoo.com/");

    static final String LANG = "en-US";
    static final String REGION = "US";

    /**
     * yfinance's {@code _NEWS_GRAPHQL_QUERY_}. Assets only resolve when a field takes {@code
     * $clientContext} ({@code previewUrl}, {@code clickthroughUrl}); otherwise every item is an
     * {@code AssetError}.
     */
    static final String QUERY = """
            query FinanceTickerListNews($listInput: LightyearListInput!, $clientContext: ClientContext!, \
            $mlRecsInput: MLRecsInput!, $gqlContext: [GqlContext] = [], $imageResize: [ImageResizeInput!]! = [], \
            $mlRecsFirst: Int, $after: String) {
              lightyearList: financeTickerList(list_input: $listInput, cc: $clientContext) {
                main: mlRecsStream(mlRecsInput: $mlRecsInput, first: $mlRecsFirst, after: $after) {
                  edges { node { asset(gqlContext: $gqlContext) {
                    __typename
                    ... on Story { id: uuid title previewUrl(cc: $clientContext) isPremiumNews \
            contentAttributes { ...Attrs } finance { ...Tickers } }
                    ... on Video { id: uuid title previewUrl(cc: $clientContext) contentAttributes { ...Attrs } \
            finance { ...Tickers } }
                    ... on Outlink { id: uuid title: headline description displayTime url \
            provider { displayName url } contentAttributes { thumbnail { ...Image } } }
                  } } }
                  pageInfo { hasNextPage endCursor }
                }
              }
            }
            fragment Image on Image { url height width resized(resizeInput: $imageResize) \
            { url height width transformLabel } }
            fragment Attrs on ContentAttributes {
              description summary publishTime displayTime isHosted canonicalUrl clickthroughUrl(cc: $clientContext)
              provider { displayName url } thumbnail { ...Image }
            }
            fragment Tickers on Finance { stockTickers { symbol } }
            """;

    /** GraphQL {@code __typename} of the assets kept, mapped to yfinance's {@code contentType}. */
    private static final Map<String, String> CONTENT_TYPES =
            Map.of("Story", "STORY", "Video", "VIDEO", "Outlink", "OUTLINK");

    private final YahooSession session;

    public NewsEndpoint(YahooSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    /**
     * Up to {@code count} articles about {@code symbol} from {@code tab}, newest first; empty when
     * Yahoo has none.
     *
     * @throws IllegalArgumentException when {@code count} is not positive
     * @throws YFDataException when Yahoo Finance is down, answers a GraphQL error or the payload is
     *     unexpected
     */
    public List<NewsItem> news(String symbol, int count, NewsTab tab) {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(tab, "tab");
        if (count < 1) {
            throw new IllegalArgumentException("count must be positive: " + count);
        }
        var out = new ArrayList<NewsItem>(count);
        String after = null;
        while (out.size() < count) {
            HttpRequest request = HttpRequest.postJson(URL, body(symbol, tab, count - out.size(), after))
                    .withHeader("x-yahoo-cg-client-name", "finance");
            LOG.debug("{}: POST {} ({} articles of {}, after {})", symbol, URL, count - out.size(), tab, after);
            HttpResponse response = session.execute(request);
            YahooJson.checkNotDown(response);
            Page page = parsePage(YahooJson.read(response, null));
            out.addAll(page.items());
            // a repeated cursor would request the same page forever
            if (page.edges() == 0
                    || !page.hasNext()
                    || page.cursor() == null
                    || page.cursor().equals(after)) {
                break;
            }
            after = page.cursor();
        }
        return List.copyOf(out.size() > count ? out.subList(0, count) : out);
    }

    /** The request body: yfinance's variables, ranked purely by recency so items come newest first. */
    static String body(String symbol, NewsTab tab, int first, @Nullable String after) {
        String slug = "list=finance-" + REGION + "-" + LANG + "-ticker-" + tab.listName();
        ObjectNode body = YahooJson.mapper().createObjectNode();
        body.put("operationName", "FinanceTickerListNews");
        body.put("query", QUERY);
        ObjectNode variables = body.putObject("variables");

        ObjectNode client = variables.putObject("clientContext");
        client.put("device", "desktop");
        client.put("lang", LANG);
        client.put("region", REGION);
        client.put("site", "finance");

        variables.putArray("gqlContext").addObject().put("listAlias", slug);

        ObjectNode resize = variables.putArray("imageResize").addObject();
        resize.putArray("operations").add("resizefill_w170_h128");
        resize.put("transformLabel", "170x128");

        ObjectNode listInput = variables.putObject("listInput");
        listInput.put("disableDedupe", false);
        listInput.put("enableBlockedContent", false);
        listInput.put("enableQueryTimeLicenseCheck", true);
        listInput.put("filterClientContext", false);
        listInput.put("getFullList", true);
        listInput.putObject("queryVariables").putArray("tickerSymbol").add(symbol);
        listInput.put("slug", slug);

        ObjectNode mlRecs = variables.putObject("mlRecsInput");
        mlRecs.put("count", 200);
        mlRecs.put("instance", "FINANCE");
        // aboutnessWeight 0 ranks by recency only (the news page uses 0.05, which mixes in relevance)
        ObjectNode rank = mlRecs.putObject("rankInput").putObject("financeQuoteNewsV2");
        rank.put("aboutnessWeight", 0);
        rank.put("boostDurationHours", 16);
        rank.put("halfLifeHours", 24);
        rank.put("recencyWeight", 1);
        rank.putArray("tickerSymbol").add(symbol);

        variables.put("mlRecsFirst", first);
        if (after == null) {
            variables.putNull("after");
        } else {
            variables.put("after", after);
        }
        return body.toString();
    }

    /**
     * One page of a {@code FinanceTickerListNews} response.
     *
     * @param items the articles, {@code AssetError}s and unknown types dropped
     * @param edges the number of edges, including dropped ones
     * @param hasNext {@code pageInfo.hasNextPage}
     * @param cursor {@code pageInfo.endCursor}
     */
    record Page(
            List<NewsItem> items,
            int edges,
            boolean hasNext,
            @Nullable String cursor) {}

    static Page parsePage(JsonNode root) {
        JsonNode list = root.path("data").path("lightyearList");
        JsonNode errors = root.path("errors");
        if (errors.isArray() && !errors.isEmpty() && !list.isObject()) {
            JsonNode error = errors.get(0);
            String code = text(error.path("extensions").path("code"));
            String message = text(error.path("message"));
            throw new YFDataException(
                    "Yahoo news GraphQL error" + (code == null ? "" : " " + code)
                            + (message == null ? "" : ": " + message),
                    root.toString());
        }
        JsonNode stream = list.path("main");
        JsonNode edges = stream.path("edges");
        if (edges.isMissingNode() || edges.isNull()) {
            return new Page(List.of(), 0, false, null);
        }
        if (!edges.isArray()) {
            throw new YFDataException("news edges are not a list", root.toString());
        }
        var items = new ArrayList<NewsItem>(edges.size());
        for (JsonNode edge : edges) {
            NewsItem item = article(edge.path("node").path("asset"));
            if (item != null) {
                items.add(item);
            }
        }
        JsonNode pageInfo = stream.path("pageInfo");
        return new Page(
                List.copyOf(items),
                edges.size(),
                pageInfo.path("hasNextPage").asBoolean(false),
                text(pageInfo.path("endCursor")));
    }

    /** One asset as a {@link NewsItem}, or {@code null} for an {@code AssetError} or an unusable item. */
    private static @Nullable NewsItem article(JsonNode asset) {
        String contentType = CONTENT_TYPES.get(text(asset.path("__typename")));
        String id = text(asset.path("id"));
        String title = text(asset.path("title"));
        if (contentType == null || id == null || title == null) {
            return null;
        }
        JsonNode attrs = asset.path("contentAttributes");
        boolean outlink = "OUTLINK".equals(contentType);
        String link = outlink
                ? text(asset.path("url"))
                : firstText(attrs.path("canonicalUrl"), attrs.path("clickthroughUrl"));
        JsonNode provider = outlink ? asset.path("provider") : attrs.path("provider");
        var related = new ArrayList<String>();
        for (JsonNode t : asset.path("finance").path("stockTickers")) {
            String s = text(t.path("symbol"));
            if (s != null) {
                related.add(s);
            }
        }
        return new NewsItem(
                id,
                title,
                text(attrs.path("summary")),
                text(provider.path("displayName")),
                link,
                instant(firstText(attrs.path("publishTime"), asset.path("displayTime"))),
                contentType,
                text(attrs.path("thumbnail").path("url")),
                related,
                plainMap(asset));
    }

    /** Articles of a {@code /v1/finance/search} response. */
    public static List<NewsItem> parseSearch(JsonNode root) {
        JsonNode news = root.path("news");
        if (news.isMissingNode() || news.isNull()) {
            return List.of();
        }
        if (!news.isArray()) {
            throw new YFDataException("search news is not a list", root.toString());
        }
        var out = new ArrayList<NewsItem>(news.size());
        for (JsonNode article : news) {
            String id = text(article.path("uuid"));
            String title = text(article.path("title"));
            if (id == null || title == null) {
                continue;
            }
            JsonNode time = article.path("providerPublishTime");
            var related = new ArrayList<String>();
            for (JsonNode t : article.path("relatedTickers")) {
                String s = text(t);
                if (s != null) {
                    related.add(s);
                }
            }
            out.add(new NewsItem(
                    id,
                    title,
                    null,
                    text(article.path("publisher")),
                    text(article.path("link")),
                    time.isNumber() ? Instant.ofEpochSecond(time.longValue()) : null,
                    text(article.path("type")),
                    searchThumbnail(article.path("thumbnail")),
                    related,
                    plainMap(article)));
        }
        return List.copyOf(out);
    }

    /** The original-size thumbnail of a search article: {@code originalUrl}, else the {@code original} resolution, else the first. */
    private static @Nullable String searchThumbnail(JsonNode thumbnail) {
        String original = text(thumbnail.path("originalUrl"));
        if (original != null) {
            return original;
        }
        String first = null;
        for (JsonNode resolution : thumbnail.path("resolutions")) {
            String url = text(resolution.path("url"));
            if (url == null) {
                continue;
            }
            if ("original".equals(text(resolution.path("tag")))) {
                return url;
            }
            if (first == null) {
                first = url;
            }
        }
        return first;
    }

    private static @Nullable Instant instant(@Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeException e) {
            LOG.debug("ignoring unparsable news time {}", text);
            return null;
        }
    }

    private static @Nullable String firstText(JsonNode a, JsonNode b) {
        String first = text(a);
        return first != null ? first : text(b);
    }
}
