package com.finalysis.chat.tool;

import com.finalysis.alert.AlertListResponse;
import com.finalysis.analytics.AccountTotalsResponse;
import com.finalysis.analytics.CategoryTotalsResponse;
import com.finalysis.analytics.ComparisonResponse;
import com.finalysis.analytics.CoverageResponse;
import com.finalysis.analytics.DrillDownFilter;
import com.finalysis.analytics.DrillDownResponse;
import com.finalysis.analytics.MerchantTotalsResponse;
import com.finalysis.analytics.MonthRange;
import com.finalysis.analytics.MonthlyTotalsResponse;
import com.finalysis.analytics.RecurringChargesResponse;
import com.finalysis.analytics.TrendsResponse;
import com.finalysis.analytics.YearlyTotalsResponse;
import com.finalysis.tax.TaxFilter;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

/**
 * What a tool read: the Phase 5 service's own record, unchanged (for the two search tools, the drill-down totals of each
 * merchant group they read). It never leaves the machine as is: the executor hands
 * it to the outbound projection, one view per kind (docs/plans/phase-6.md §12.1), and the projection's switch over this
 * sealed type makes a tool without a view a compile error.
 */
public sealed interface ToolRead {

    record MonthTotals(MonthlyTotalsResponse response) implements ToolRead {
    }

    record CategoryTotals(CategoryTotalsResponse response) implements ToolRead {
    }

    record AccountTotals(AccountTotalsResponse response) implements ToolRead {
    }

    /**
     * @param earlierDataFrom the data's first month when the tool's default range was cut and starts after it
     *                        ({@link DataMonths}); null otherwise
     */
    record TopMerchants(MerchantTotalsResponse response, YearMonth earlierDataFrom) implements ToolRead {
    }

    record Trends(TrendsResponse response) implements ToolRead {
    }

    record Comparison(ComparisonResponse response) implements ToolRead {
    }

    /** @param limit  how many rows the model asked for; the page holds as many at most
     * @param filter the drill-down it ran, for the total's citation
     */
    record Transactions(DrillDownResponse response, int limit, DrillDownFilter filter, YearMonth earlierDataFrom)
            implements ToolRead {

        /** The account it was filtered to, or null. */
        public Long accountId() {
            return filter.accountId().orElse(null);
        }
    }

    /**
     * @param byMerchant the call named a merchant: its series then carry the change from their first to their last
     *                   amount (step 10-15, docs/plans/phase-10.md §21.4). The list without a merchant is what it
     *                   was: 25 series of ten years fill the 8 KB a result may have, and two more fields a series
     *                   would cut the list short
     */
    record Recurring(RecurringChargesResponse response, boolean byMerchant) implements ToolRead {

        public Recurring(RecurringChargesResponse response) {
            this(response, false);
        }
    }

    /** {@code get_yearly_totals} (docs/plans/phase-10.md §15.2 c): one row a year, and the range's total. */
    /** @param tax the tax-mark filter the totals were read with (§18.4); {@link TaxFilter#NONE} without one */
    record YearlyTotals(YearlyTotalsResponse response, TaxFilter tax) implements ToolRead {

        public YearlyTotals(YearlyTotalsResponse response) {
            this(response, TaxFilter.NONE);
        }
    }

    /**
     * @param earlierDataFrom the data's first month when the tool's default range was cut and starts after it
     *                        ({@link DataMonths}); null otherwise
     */
    record Alerts(AlertListResponse response, YearMonth earlierDataFrom) implements ToolRead {

        public Alerts(AlertListResponse response) {
            this(response, null);
        }
    }

    record Coverage(CoverageResponse response) implements ToolRead {
    }

    /**
     * {@code search_transactions} (§4.3): the candidates, name matches first, then by meaning, each with its spending
     * over the range; and the index's coverage.
     *
     * @param range        the months the spending covers; null without candidates or data
     * @param byMeaning    whether the search used a vector (false: by name only)
     */
    record Search(MonthRange range, List<CategoryMatch> categories, List<Candidate> candidates,
                  MerchantSearchQuery.Coverage coverage, boolean byMeaning, YearMonth earlierDataFrom)
            implements ToolRead {

        public Search {
            categories = List.copyOf(categories);
            candidates = List.copyOf(candidates);
        }

        public Search(MonthRange range, List<Candidate> candidates, MerchantSearchQuery.Coverage coverage,
                      boolean byMeaning) {
            this(range, List.of(), candidates, coverage, byMeaning, null);
        }

        /**
         * How a candidate was found: its name holds every word of the search ({@code NAME}) or some useful one
         * ({@code WORD}, step 8e), by its document ({@code MEANING}), or as a merchant of a category the search matched
         * ({@code CATEGORY}, step 8b).
         */
        public enum Match { NAME, WORD, MEANING, CATEGORY }

        /** A category the search matched, by its name ({@code NAME}, similarity null) or by meaning. */
        public record CategoryMatch(String category, Match match, BigDecimal similarity) {
        }

        /**
         * @param similarity cosine similarity to two decimals: the merchant's, or for {@code CATEGORY} its category's;
         *                   null when found by a name
         */
        public record Candidate(Match match, BigDecimal similarity, MerchantSpend spend) {
        }
    }

    /**
     * {@code get_merchant_totals} (§3.2): each merchant group's spending over the range, and their sum, in Java.
     *
     * @param range the months covered; null when there is no data
     */
    record MerchantTotals(MonthRange range, Long accountId, List<MerchantSpend> merchants, BigDecimal combinedSpent,
                          int combinedCount, YearMonth earlierDataFrom) implements ToolRead {

        public MerchantTotals {
            merchants = List.copyOf(merchants);
        }
    }
}
