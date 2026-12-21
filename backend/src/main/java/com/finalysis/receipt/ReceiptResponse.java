package com.finalysis.receipt;

import java.time.OffsetDateTime;

/**
 * One receipt's metadata (docs/plans/phase-10.md §20.2). Never the stored name or a path: the file is read through
 * {@code GET /api/transactions/{txnId}/receipts/{id}/file}.
 *
 * @param name        the uploaded file's name, cleaned; for display only
 * @param sizeBytes   the stored file's size
 * @param size        the same as a person reads it ("1.2 MB"), computed here
 * @param shownInline whether the viewer draws it (an image a browser shows, or a HEIC with a preview); the others
 *                    are offered as a download
 * @param hasPreview  a HEIC with a JPEG preview: the viewer draws {@code .../file?preview=true}
 * @param textState   where reading its text stands (docs/plans/phase-10.md §25.3). The text itself is never here:
 *                    it is read through {@code GET .../receipts/{id}/text}
 * @param textNote    why it failed or was not read, as a sentence; null otherwise
 * @param textRetryable whether "Try again" applies
 * @param textReadAt  when it was read; null unless read
 * @param textReader  what read it
 */
public record ReceiptResponse(long id, long txnId, String name, ReceiptKind kind, long sizeBytes, String size,
                              boolean shownInline, OffsetDateTime createdAt, boolean hasPreview,
                              ReceiptTextState textState, String textNote, boolean textRetryable,
                              OffsetDateTime textReadAt, String textReader) {
}
