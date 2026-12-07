package com.finalysis.categorize;

/**
 * {@code GET /api/categorization/pending} (docs/plans/phase-10.md §16.1): what waits, as counts. A read: it starts
 * nothing, and no model is called.
 *
 * @param uncategorized txns without a category (the "Needs a category" count)
 * @param waitingForAi  those the AI stage hasn't tried and would send at its next run; the rest of
 *                      {@code uncategorized} need the user
 */
public record PendingResponse(long uncategorized, long waitingForAi) {
}
