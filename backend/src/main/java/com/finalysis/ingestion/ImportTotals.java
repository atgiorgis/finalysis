package com.finalysis.ingestion;

/**
 * What a batch of imports added up to ({@code GET /api/statements/totals}, docs/plans/phase-10.md §22.4), counted
 * in SQL so the page adds nothing up. A statement deleted since is in none of the counts.
 *
 * @param statements   the statements among the ids that exist
 * @param transactions the transactions they own (rows that were duplicates of earlier imports are not theirs)
 * @param needsReview  those of them waiting in the review queue
 */
public record ImportTotals(long statements, long transactions, long needsReview) {
}
