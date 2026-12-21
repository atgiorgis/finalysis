package com.finalysis.receipt;

import java.time.OffsetDateTime;

/**
 * A receipt's text, for the user who attached it (docs/plans/phase-10.md §25.3). The one response that carries it.
 *
 * @param text   the lines as read, one per line; null unless {@code state} is {@code READ}
 * @param reader what read it, as stored
 */
public record ReceiptTextResponse(long receiptId, ReceiptTextState state, String text, OffsetDateTime readAt,
                                  String reader) {

    /** Never the text. */
    @Override
    public String toString() {
        return "ReceiptTextResponse[" + receiptId + ", " + state + "]";
    }
}
