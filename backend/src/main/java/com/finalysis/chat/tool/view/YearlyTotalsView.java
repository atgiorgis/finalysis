package com.finalysis.chat.tool.view;

import static com.finalysis.chat.tool.view.OutboundKind.ALIAS;
import static com.finalysis.chat.tool.view.OutboundKind.CATEGORY;
import static com.finalysis.chat.tool.view.OutboundKind.COUNT;
import static com.finalysis.chat.tool.view.OutboundKind.MERCHANT;
import static com.finalysis.chat.tool.view.OutboundKind.MONEY;
import static com.finalysis.chat.tool.view.OutboundKind.REF;
import static com.finalysis.chat.tool.view.OutboundKind.YEAR;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * {@code get_yearly_totals} (docs/plans/phase-10.md §15.2 c): one row per calendar year and the range's total, each
 * with its ref. {@code spent} and {@code received} are positive magnitudes, {@code net} signed. The two "highest"
 * years are chosen in Java among the full years; {@code partialYears} lists the years they leave out.
 *
 * @param merchant  the merchant asked for, when it is one; null without a merchant and with several
 * @param merchants only with several merchants (docs/plans/phase-10.md §17.3, step 10-12a): each one's own total
 *                  over the range. The yearly rows and {@code total} are then these merchants together, summed by
 *                  the app. Left out otherwise, so a result for no merchant or for one is what it was before
 */
public record YearlyTotalsView(@Outbound(YEAR) Integer fromYear, @Outbound(YEAR) Integer toYear,
                               @Outbound(ALIAS) String account, @Outbound(CATEGORY) String category,
                               @Outbound(MERCHANT) String merchant, List<Row> years, Total total,
                               @Outbound(YEAR) Integer highestSpentYear, @Outbound(YEAR) Integer highestReceivedYear,
                               @Outbound(YEAR) List<Integer> partialYears,
                               @JsonInclude(JsonInclude.Include.NON_NULL) List<Merchant> merchants) {

    /** One of several merchants: its own total over the whole range. */
    public record Merchant(@Outbound(REF) String ref, @Outbound(MERCHANT) String merchant,
                           @Outbound(MONEY) String spent, @Outbound(COUNT) Integer spentCount,
                           @Outbound(MONEY) String received, @Outbound(COUNT) Integer receivedCount,
                           @Outbound(MONEY) String net, @Outbound(COUNT) Integer count) {
    }

    /**
     * @param spentCount     the transactions behind {@code spent}, right after it (step 10-12b, §17.4: with one count
     *                       for both measures, "spent 75,196.11 across 921 transactions" was the only reading)
     * @param receivedCount  the transactions behind {@code received}
     * @param count          both together
     * @param monthsWithData months of the year the data covers, 0 to 12; under 12 the year is partial
     */
    public record Row(@Outbound(REF) String ref, @Outbound(YEAR) Integer year, @Outbound(MONEY) String spent,
                      @Outbound(COUNT) Integer spentCount, @Outbound(MONEY) String received,
                      @Outbound(COUNT) Integer receivedCount, @Outbound(MONEY) String net,
                      @Outbound(COUNT) Integer count, @Outbound(COUNT) Integer monthsWithData) {
    }

    /** The whole range, summed by the app. */
    public record Total(@Outbound(REF) String ref, @Outbound(MONEY) String spent, @Outbound(COUNT) Integer spentCount,
                        @Outbound(MONEY) String received, @Outbound(COUNT) Integer receivedCount,
                        @Outbound(MONEY) String net, @Outbound(COUNT) Integer count) {
    }
}
