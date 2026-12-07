package com.finalysis.transaction;

import java.time.LocalDate;
import java.util.List;

/**
 * One page of {@code GET /api/transactions/uncategorized-merchants}: the txns without a category, grouped by merchant
 * (docs/plans/phase-10.md §16.1), so years of one merchant are one row to decide, not hundreds. The same txns as
 * {@code GET /api/transactions?uncategorized=true} lists.
 *
 * @param page         zero-based
 * @param total        groups in all, on every page
 * @param transactions txns without a category in all, on every page
 */
public record UncategorizedMerchantsPage(List<Group> items, int page, int size, long total, long transactions) {

    /**
     * @param merchant  the cleaned merchant; null for the group of txns without one
     * @param count     its txns without a category
     * @param firstDate the earliest {@code txn_date} among them
     * @param lastDate  the latest
     */
    public record Group(String merchant, long count, LocalDate firstDate, LocalDate lastDate) {
    }
}
