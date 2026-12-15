package io.github.andreygrigoriev.yfin.request;

/** Which news stream {@link io.github.andreygrigoriev.yfin.Ticker#news(int, NewsTab)} reads (yfinance {@code tab}). */
public enum NewsTab {
    /** Latest news articles (yfinance {@code "news"}, the default). */
    NEWS("news"),
    /** News and press releases (yfinance {@code "all"}). */
    ALL("all"),
    /** Press releases only (yfinance {@code "press releases"}). */
    PRESS_RELEASES("pressrelease");

    private final String listName;

    NewsTab(String listName) {
        this.listName = listName;
    }

    /** The last part of Yahoo's news list slug for this tab, e.g. {@code pressrelease}. */
    public String listName() {
        return listName;
    }
}
