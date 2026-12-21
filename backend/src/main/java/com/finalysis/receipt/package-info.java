/**
 * Receipts (Phase 10 step 10-13b, docs/plans/phase-10.md §20; ACC-03): files a user attaches to a transaction, kept
 * inside the vault under generated names, with their metadata in {@code txn_receipt}. The type comes from the bytes,
 * images lose their embedded metadata before they are stored, and a file is served only as an attachment with a fixed
 * content type. Local only: nothing here is sent to a model or a server, and chat depends on nothing in this package.
 *
 * <p>Step 10-19 (§25): an image receipt's printed text is read on this computer by the operating system's own text
 * recognition ({@link com.finalysis.receipt.ReceiptTextReader}; on a Mac, {@code MacVisionReader}) and kept in
 * {@code txn_receipt_text}, which {@link com.finalysis.receipt.ReceiptTextService} alone writes. The text is local
 * only too: one endpoint returns it to the user, and it is in no tool result, no export and no log line.
 */
package com.finalysis.receipt;
