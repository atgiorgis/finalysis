package com.finalysis.chat.tool.view;

import com.fasterxml.jackson.annotation.JsonInclude;
import static com.finalysis.chat.tool.view.OutboundKind.*;

import java.util.List;

/**
 * {@code get_recurring_charges} (§3.2): monthly series; amounts are positive = money out.
 *
 * <p>When the call names a merchant, each series also carries {@code changeFromFirst}, the last amount less the
 * first (signed; positive when the price went up), and {@code changePercentFromFirst}, that change as a percent of
 * the first amount (step 10-15, docs/plans/phase-10.md §21.4): both computed by the app, so a price change is quoted
 * and never subtracted by a model. They are left out of the list without a merchant, which is then what it was: 25
 * series of ten years fill the 8 KB a result may have.
 */
public record RecurringView(@Outbound(ALIAS) String account, @Outbound(ENUM) String status, List<Series> items,
                            @Outbound(FLAG) Boolean truncated) {

    public record Series(@Outbound(REF) String ref, @Outbound(MERCHANT) String merchant, @Outbound(ALIAS) String account,
                         @Outbound(CATEGORY) String category, @Outbound(ENUM) String cadence,
                         @Outbound(MONEY) String typicalAmount, @Outbound(MONEY) String firstAmount,
                         @Outbound(MONEY) String lastAmount,
                         @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(MONEY) String changeFromFirst,
                         @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(PERCENT) String changePercentFromFirst,
                         @Outbound(FLAG) Boolean fixedPrice, @Outbound(COUNT) Integer occurrences,
                         @Outbound(DATE) String firstDate, @Outbound(DATE) String lastDate,
                         @Outbound(DATE) String nextExpectedDate, @Outbound(ENUM) String status) {
    }
}
