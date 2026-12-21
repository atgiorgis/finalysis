package com.finalysis.chat.tool.view;

import static com.finalysis.chat.tool.view.OutboundKind.ALIAS;
import static com.finalysis.chat.tool.view.OutboundKind.CATEGORY;
import static com.finalysis.chat.tool.view.OutboundKind.DATE;
import static com.finalysis.chat.tool.view.OutboundKind.ENUM;
import static com.finalysis.chat.tool.view.OutboundKind.FLAG;
import static com.finalysis.chat.tool.view.OutboundKind.MERCHANT;
import static com.finalysis.chat.tool.view.OutboundKind.MONEY;
import static com.finalysis.chat.tool.view.OutboundKind.REF;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One transaction: its ref, date, signed amount, merchant (outbound text), category, bucket and account alias. No id,
 * raw description, counterparty or statement line. {@code hasReceipt} only in a list filtered by receipts (step 10-20):
 * whether a receipt is attached, and nothing of the receipt.
 */
public record TxnView(@Outbound(REF) String ref, @Outbound(DATE) String date, @Outbound(MONEY) String amount,
                      @Outbound(MERCHANT) String merchant, @Outbound(CATEGORY) String category,
                      @Outbound(ENUM) String bucket, @Outbound(ALIAS) String account,
                      @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(FLAG) Boolean hasReceipt) {

    /** The same row saying whether a receipt is attached; null leaves it unsaid. */
    public TxnView withHasReceipt(Boolean hasReceipt) {
        return new TxnView(ref, date, amount, merchant, category, bucket, account, hasReceipt);
    }

    /** Without {@code hasReceipt}: every list that was not filtered by receipts. */
    public TxnView(String ref, String date, String amount, String merchant, String category, String bucket,
                   String account) {
        this(ref, date, amount, merchant, category, bucket, account, null);
    }
}
