package com.finalysis.chat.tool;

import com.finalysis.analytics.MonthRange;

/**
 * Transactions without a category in the months a category's total covers (docs/plans/phase-10.md §17.4, part D2):
 * they are in no category's total, so the total may be short by some of them. With 503 transactions awaiting review,
 * ten years of groceries came to 1,869 transactions where the categorized data has 1,925, and nothing said so.
 *
 * @param range     the months counted
 * @param accountId the account the total was filtered to, or null
 * @param count     the uncategorized transactions there, transfers between own accounts left out; at least 1
 */
public record UncategorizedNote(MonthRange range, Long accountId, int count) {
}
