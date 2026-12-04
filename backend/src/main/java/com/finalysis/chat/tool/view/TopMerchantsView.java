package com.finalysis.chat.tool.view;

import com.fasterxml.jackson.annotation.JsonInclude;
import static com.finalysis.chat.tool.view.OutboundKind.*;

import java.util.List;

/**
 * {@code get_top_merchants} (§3.2): merchants by `spent` (positive = money out after refunds), and the rest, so the list
 * adds up to `totalSpent`. A null merchant is the group of rows without one.
 *
 * @param earlierDataFrom only when the tool chose the range itself and the data starts before {@code from}: the
 *                        data's first month (step 10-10). {@code from} is then where this result starts, not where
 *                        the data does. Left out otherwise, so a result on a short history is unchanged
 */
public record TopMerchantsView(@Outbound(MONTH) String from, @Outbound(MONTH) String to,
                               @Outbound(ALIAS) String account, @Outbound(CATEGORY) String category,
                               List<Merchant> items, @Outbound(MONEY) String othersSpent,
                               @Outbound(COUNT) Integer othersCount, @Outbound(MONEY) String totalSpent,
                               @Outbound(COUNT) Integer totalCount,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(MONTH) String earlierDataFrom) {

    /** Without {@code earlierDataFrom}: the range was given, or nothing was cut. */
    public TopMerchantsView(String from, String to, String account, String category, List<Merchant> items, String othersSpent, Integer othersCount, String totalSpent, Integer totalCount) {
        this(from, to, account, category, items, othersSpent, othersCount, totalSpent, totalCount, null);
    }

    public record Merchant(@Outbound(REF) String ref, @Outbound(MERCHANT) String merchant,
                           @Outbound(MONEY) String spent, @Outbound(COUNT) Integer count,
                           @Outbound(DATE) String firstDate, @Outbound(DATE) String lastDate,
                           @Outbound(CATEGORY) String category) {
    }
}
