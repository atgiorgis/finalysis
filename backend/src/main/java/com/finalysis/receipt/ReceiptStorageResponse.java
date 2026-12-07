package com.finalysis.receipt;

/**
 * {@code GET /api/receipts/storage}: room in the vault, for Settings (docs/plans/phase-10.md §20.1). Bytes, and each
 * figure as text computed here, since the frontend formats nothing.
 *
 * @param vault         false with the vault off: receipts can't be kept, and the volume fields are null
 * @param totalBytes    the vault volume's size
 * @param usedBytes     what is used on it, by the database, kept statements, receipts and everything else
 * @param freeBytes     what is free
 * @param receiptCount  every receipt
 * @param receiptsBytes their files' sizes together, summed in SQL
 */
public record ReceiptStorageResponse(boolean vault, Long totalBytes, String total, Long usedBytes, String used,
                                     Long freeBytes, String free, long receiptCount, long receiptsBytes,
                                     String receipts) {
}
