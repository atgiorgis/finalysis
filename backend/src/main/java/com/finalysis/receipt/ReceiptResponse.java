package com.finalysis.receipt;

import java.time.OffsetDateTime;

/**
 * One receipt's metadata (docs/plans/phase-10.md §20.2). Never the stored name or a path: the file is read through
 * {@code GET /api/transactions/{txnId}/receipts/{id}/file}.
 *
 * @param name        the uploaded file's name, cleaned; for display only
 * @param sizeBytes   the stored file's size
 * @param size        the same as a person reads it ("1.2 MB"), computed here
 * @param shownInline whether the viewer draws it; the others are offered as a download
 */
public record ReceiptResponse(long id, long txnId, String name, ReceiptKind kind, long sizeBytes, String size,
                              boolean shownInline, OffsetDateTime createdAt) {
}
