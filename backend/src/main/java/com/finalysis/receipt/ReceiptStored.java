package com.finalysis.receipt;

/** A receipt's file and row are stored (docs/plans/phase-10.md §25.3): its text can be queued for reading. */
record ReceiptStored(long receiptId, ReceiptKind kind) {
}
