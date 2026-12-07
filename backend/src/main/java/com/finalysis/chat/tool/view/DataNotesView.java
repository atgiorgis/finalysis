package com.finalysis.chat.tool.view;

import static com.finalysis.chat.tool.view.OutboundKind.ALIAS;
import static com.finalysis.chat.tool.view.OutboundKind.COUNT;
import static com.finalysis.chat.tool.view.OutboundKind.ENUM;
import static com.finalysis.chat.tool.view.OutboundKind.MONTH;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * The data-quality flags of the months a result used (docs/plans/phase-6.md §3.1), for the tools whose own view has
 * none: each flag's type, account alias and month. And, for a category's figures, how many transactions of their
 * months have no category (step 10-12b). Both are written into the result's one {@code dataNotes} list.
 */
public record DataNotesView(List<FlagView> notes, List<Uncategorized> uncategorized) {

    /**
     * A note on a category's figures (docs/plans/phase-10.md §17.4, part D2): {@code count} transactions from
     * {@code from} to {@code to} have no category yet, so they are in no category's total. The type says what it is.
     *
     * @param account only when the figures were for one account
     */
    public record Uncategorized(@Outbound(ENUM) String type, @Outbound(COUNT) Integer count,
                                @Outbound(MONTH) String from, @Outbound(MONTH) String to,
                                @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(ALIAS) String account) {

        /** The type every such note carries. */
        public static final String TYPE = "UNCATEGORIZED_IN_NO_CATEGORY_TOTAL";
    }

    public DataNotesView(List<FlagView> notes) {
        this(notes, List.of());
    }

    public boolean isEmpty() {
        return notes.isEmpty() && uncategorized.isEmpty();
    }
}
