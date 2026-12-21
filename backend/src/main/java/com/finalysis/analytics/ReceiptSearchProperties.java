package com.finalysis.analytics;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How close a spelling must be to match a receipt's words ({@code finalysis.receipts.search},
 * docs/plans/phase-10.md §26.4): two floors on pg_trgm's word similarity (0 to 1), settled by the table of pairs in
 * the plan (decimals, like every other number in this package) and held by a test of the transaction API.
 *
 * @param appFloor  in the app's own search, 0.45: weaker matches are shown too, ranked below the strong ones,
 *                  because the user sees the matching line and can judge it
 * @param toolFloor for a chat tool's {@code receiptWords} filter, 0.60: its rows are newest first and carry nothing
 *                  that tells a strong match from a weak one, so only whole words and close spellings count
 */
@ConfigurationProperties("finalysis.receipts.search")
public record ReceiptSearchProperties(@DefaultValue("0.45") BigDecimal appFloor,
                                      @DefaultValue("0.60") BigDecimal toolFloor) {

    public ReceiptSearchProperties {
        if (appFloor.signum() <= 0 || toolFloor.compareTo(appFloor) < 0 || toolFloor.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException(
                    "finalysis.receipts.search: 0 < app-floor <= tool-floor <= 1");
        }
    }
}
