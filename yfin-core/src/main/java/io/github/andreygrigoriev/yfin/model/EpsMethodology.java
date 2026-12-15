package io.github.andreygrigoriev.yfin.model;

/**
 * How EPS figures are computed (yfinance's {@code methodology} argument and column). Without one,
 * Yahoo serves the ticker's default methodology.
 */
public enum EpsMethodology {
    /** Reported (GAAP) EPS. */
    GAAP,
    /** Normalized (non-GAAP) EPS, adjusted for one-off items. */
    NORMALIZED
}
