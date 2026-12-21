package com.finalysis.receipt;

/** Where a receipt's text stands (docs/plans/phase-10.md §25.3). {@code PENDING} is also the queue: waiting to be read. */
public enum ReceiptTextState {
    /** Waiting to be read, or being read now. */
    PENDING,
    /** Read; the text is stored. */
    READ,
    /** Read, and nothing readable was found. Final: not tried again. */
    NO_TEXT,
    /** The reading failed, for {@link ReceiptTextReason}; the user can ask for another try. */
    FAILED,
    /** Not read and not going to be as things are: a PDF, or no reader on this computer. */
    NOT_READ
}
