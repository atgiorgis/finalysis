package com.finalysis.analytics;

import com.finalysis.api.ApiMoney;
import java.math.BigDecimal;
import java.util.List;

/**
 * One row per calendar year over any range of years (docs/plans/phase-10.md §15.2 c), and the range's total. It is
 * the one totals read without the {@code max-months} bound: that bound keeps a result from growing with the months,
 * and this result has one row a year, at most {@value YearlyTotalsService#MAX_YEARS}. Every figure is computed here;
 * the total is its own sum over the range, not the rows added up by a caller.
 *
 * <p>Amounts follow the comparison's conventions: {@code spent} and {@code received} are positive magnitudes
 * ({@code spent} is the spending rows' net, negated, so a refund lowers it), {@code net} is signed, received less
 * spent. Transfers between the user's own accounts are in none of them. With a category: what it spent from its
 * expense rows, what it received from its income and refund rows. With merchants: their spending and income rows,
 * all of them together in every year's row and in the total (one sum over all of them, not their rows added up),
 * and each one's own total over the range in {@code merchants} (docs/plans/phase-10.md §17.3).
 *
 * @param fromYear            the first year; null without statements
 * @param toYear              the last year; null without statements
 * @param accountId           one account's txns, or null for the household
 * @param category            the category asked for, or null
 * @param merchants           each merchant asked for, in the order given, with its own total over the range; empty
 *                            without a merchant, and empty without statements
 * @param years               oldest first; empty without statements
 * @param total               the whole range, {@code fromYear}-01 to {@code toYear}-12; null without statements
 * @param highestSpentYear    the full year with the largest {@code spent} (the earliest of equals); null when the
 *                            range has no full year or nothing was spent
 * @param highestReceivedYear the same for {@code received}
 * @param partialYears        the years with fewer than twelve months of data, which the two "highest" fields leave
 *                            out: a year the data starts or ends in can't be compared with a whole one
 */
public record YearlyTotalsResponse(Integer fromYear, Integer toYear, Long accountId, CategoryRef category,
                                   List<Merchant> merchants, List<Year> years, Total total,
                                   Integer highestSpentYear, Integer highestReceivedYear,
                                   List<Integer> partialYears) {

    public YearlyTotalsResponse {
        merchants = List.copyOf(merchants);
        years = List.copyOf(years);
        partialYears = List.copyOf(partialYears);
    }

    /**
     * @param spentCount     the txns behind {@code spent} (docs/plans/phase-10.md §17.4: one count for both measures
     *                       was read as the spending's)
     * @param receivedCount  the txns behind {@code received}
     * @param count          the txns behind {@code spent} and {@code received} together
     * @param monthsWithData months of the year with any statement coverage (of the account, when one is asked for),
     *                       0 to 12
     */
    public record Year(int year, @ApiMoney BigDecimal spent, int spentCount, @ApiMoney BigDecimal received,
                       int receivedCount, @ApiMoney BigDecimal net, int count, int monthsWithData) {
    }

    /**
     * One merchant asked for and its own total over the whole range.
     *
     * @param names the cleaned merchant names counted as this one, exactly as stored: one from the API; several when
     *              the chat tool's name for a merchant stands for more than one stored name
     */
    public record Merchant(List<String> names, Total total) {

        public Merchant {
            names = List.copyOf(names);
        }
    }

    public record Total(@ApiMoney BigDecimal spent, int spentCount, @ApiMoney BigDecimal received,
                        int receivedCount, @ApiMoney BigDecimal net, int count) {
    }
}
