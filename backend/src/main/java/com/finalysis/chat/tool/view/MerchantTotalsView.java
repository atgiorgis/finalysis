package com.finalysis.chat.tool.view;

import com.fasterxml.jackson.annotation.JsonInclude;
import static com.finalysis.chat.tool.view.OutboundKind.*;

import java.util.List;

/**
 * {@code get_merchant_totals} (§3.2): each merchant's spending over the range (a positive amount = money out after
 * refunds) and its category (of most of its rows, as every merchant list), and their sum, computed in Java, each by its
 * ref.
 *
 * @param earlierDataFrom only when the tool chose the range itself and the data starts before {@code from}: the
 *                        data's first month (step 10-10). {@code from} is then where this result starts, not where
 *                        the data does. Left out otherwise, so a result on a short history is unchanged
 */
public record MerchantTotalsView(@Outbound(MONTH) String from, @Outbound(MONTH) String to,
                                 @Outbound(ALIAS) String account, List<Merchant> merchants, Combined combined,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(MONTH) String earlierDataFrom) {

    /** Without {@code earlierDataFrom}: the range was given, or nothing was cut. */
    public MerchantTotalsView(String from, String to, String account, List<Merchant> merchants, Combined combined) {
        this(from, to, account, merchants, combined, null);
    }

    /**
     * @param firstSeen the date of the merchant's earliest transaction in all the data (in the account, when one is
     *                  asked for), whatever {@code from} and {@code to} are (step 10-10), with that transaction's ref;
     *                  {@code lastSeen} the latest
     */
    public record Merchant(@Outbound(REF) String ref, @Outbound(MERCHANT) String merchant,
                           @Outbound(CATEGORY) String category, @Outbound(MONEY) String spent,
                           @Outbound(COUNT) Integer count, @Outbound(DATE) String firstSeen,
                           @Outbound(REF) String firstSeenTxn, @Outbound(DATE) String lastSeen,
                           @Outbound(REF) String lastSeenTxn) {

        /** A merchant without transactions in the data. */
        public Merchant(String ref, String merchant, String category, String spent, Integer count) {
            this(ref, merchant, category, spent, count, null, null, null, null);
        }
    }

    public record Combined(@Outbound(REF) String ref, @Outbound(MONEY) String spent, @Outbound(COUNT) Integer count) {
    }
}
