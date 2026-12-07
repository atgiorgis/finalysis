package com.finalysis.analytics;

import java.time.YearMonth;
import java.util.List;

/**
 * {@code GET /api/analytics/coverage/months}: every month the household has, with its coverage and nothing else
 * (docs/plans/phase-10.md §16.1). The month picker's list: one small row a month and no totals, so unlike the totals
 * it is not under the {@code max-months} bound, and years of statements stay reachable.
 *
 * @param latestMonth         the month of the last covered day; null without statements
 * @param latestCompleteMonth the latest household month that is {@code COMPLETE}; null if none
 * @param months              from the month of the first covered day to {@code latestMonth}, oldest first; a month no
 *                            statement covers is listed as {@code NONE}
 */
public record CoverageMonthsResponse(YearMonth latestMonth, YearMonth latestCompleteMonth, List<Month> months) {

    public record Month(YearMonth month, Coverage coverage) {
    }
}
