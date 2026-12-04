package com.finalysis.chat.tool.view;

import static com.finalysis.chat.tool.view.OutboundKind.ALIAS;
import static com.finalysis.chat.tool.view.OutboundKind.CATEGORY;
import static com.finalysis.chat.tool.view.OutboundKind.COUNT;
import static com.finalysis.chat.tool.view.OutboundKind.MERCHANT;
import static com.finalysis.chat.tool.view.OutboundKind.MONEY;
import static com.finalysis.chat.tool.view.OutboundKind.REF;
import static com.finalysis.chat.tool.view.OutboundKind.YEAR;

import java.util.List;

/**
 * {@code get_yearly_totals} (docs/plans/phase-10.md §15.2 c): one row per calendar year and the range's total, each
 * with its ref. {@code spent} and {@code received} are positive magnitudes, {@code net} signed. The two "highest"
 * years are chosen in Java among the full years; {@code partialYears} lists the years they leave out.
 */
public record YearlyTotalsView(@Outbound(YEAR) Integer fromYear, @Outbound(YEAR) Integer toYear,
                               @Outbound(ALIAS) String account, @Outbound(CATEGORY) String category,
                               @Outbound(MERCHANT) String merchant, List<Row> years, Total total,
                               @Outbound(YEAR) Integer highestSpentYear, @Outbound(YEAR) Integer highestReceivedYear,
                               @Outbound(YEAR) List<Integer> partialYears) {

    /** @param monthsWithData months of the year the data covers, 0 to 12; under 12 the year is partial */
    public record Row(@Outbound(REF) String ref, @Outbound(YEAR) Integer year, @Outbound(MONEY) String spent,
                      @Outbound(MONEY) String received, @Outbound(MONEY) String net, @Outbound(COUNT) Integer count,
                      @Outbound(COUNT) Integer monthsWithData) {
    }

    /** The whole range, summed by the app. */
    public record Total(@Outbound(REF) String ref, @Outbound(MONEY) String spent, @Outbound(MONEY) String received,
                        @Outbound(MONEY) String net, @Outbound(COUNT) Integer count) {
    }
}
