package io.github.andreygrigoriev.yfin.exception;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A {@code Tickers} call that fetches one value per symbol (such as {@code info()} or {@code
 * calendar()}) failed for at least one symbol. Carries the failure of every failed symbol and the
 * values of the symbols that succeeded; each failure is also added as a suppressed exception.
 */
public class YFTickersException extends YFinanceException {

    private final Map<String, YFinanceException> failures;
    private final Map<String, ?> partialResults;

    public YFTickersException(
            String what, Map<String, ? extends YFinanceException> failures, Map<String, ?> partialResults) {
        super(what + " failed for " + failures.size() + " of " + (failures.size() + partialResults.size())
                + " symbols: " + failures.keySet());
        this.failures = Collections.unmodifiableMap(new LinkedHashMap<>(failures));
        this.partialResults = Collections.unmodifiableMap(new LinkedHashMap<>(partialResults));
        this.failures.values().forEach(this::addSuppressed);
    }

    /** Failure per failed symbol, in symbol order. */
    public Map<String, YFinanceException> failures() {
        return failures;
    }

    /**
     * Value per succeeded symbol, in symbol order. The values have the type the failed call
     * returns per symbol, e.g. {@code TickerInfo} for {@code Tickers.info()}.
     */
    public Map<String, ?> partialResults() {
        return partialResults;
    }
}
