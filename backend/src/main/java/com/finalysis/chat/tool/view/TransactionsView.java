package com.finalysis.chat.tool.view;

import com.fasterxml.jackson.annotation.JsonInclude;
import static com.finalysis.chat.tool.view.OutboundKind.*;

import java.util.List;

/**
 * {@code list_transactions} (§3.2): the total over every match, by its ref (a cell whose drill-down is this call's
 * filter, so the total can be cited), the first rows, and whether more matched.
 *
 * @param earlierDataFrom only when the tool chose the range itself and the data starts before {@code from}: the
 *                        data's first month (step 10-10). {@code from} is then where this result starts, not where
 *                        the data does. Left out otherwise, so a result on a short history is unchanged
 * @param taxDeductible   only when the call filtered by the user's tax mark (step 10-13a, §18.4): the filter it
 *                        applied, so the total is read as "what the user marked". Left out otherwise
 * @param taxType         only when the call filtered by a mark's type
 */
public record TransactionsView(@Outbound(REF) String ref, @Outbound(MONTH) String from, @Outbound(MONTH) String to,
                               FlowView total, List<TxnView> items, @Outbound(FLAG) Boolean truncated,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(MONTH) String earlierDataFrom,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(FLAG) Boolean taxDeductible,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(ENUM) String taxType) {

    /** Without a tax filter. */
    public TransactionsView(String ref, String from, String to, FlowView total, List<TxnView> items, Boolean truncated,
                            String earlierDataFrom) {
        this(ref, from, to, total, items, truncated, earlierDataFrom, null, null);
    }

    /** Without {@code earlierDataFrom}: the range was given, or nothing was cut. */
    public TransactionsView(String ref, String from, String to, FlowView total, List<TxnView> items, Boolean truncated) {
        this(ref, from, to, total, items, truncated, null);
    }
}
