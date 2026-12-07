package com.finalysis.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.analytics.CoverageResponse.DateSpan;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** {@link CoverageMap} on its own (docs/plans/phase-5.md §1.6), with the plan's sample-data example and edge cases. */
class CoverageMapTest {

    private static final long APEX = 1;
    private static final long CHECKING = 2;
    private static final long SAVINGS = 3;
    private static final long SUMMIT = 4;

    /**
     * §1.6's worked example: Apex Visa from 2026-03-15 to 2026-10-14, the other accounts April to September. March is
     * partial (Apex only, from the 15th), April to September complete, October partial; 2026-09 is the latest
     * complete month.
     */
    @Test
    void thePlansSampleDataExample() {
        CoverageMap map = new CoverageMap(Map.of(
                APEX, List.of(span("2026-03-15", "2026-10-14")),
                CHECKING, List.of(span("2026-04-01", "2026-09-30")),
                SAVINGS, List.of(span("2026-04-01", "2026-09-30")),
                SUMMIT, List.of(span("2026-04-01", "2026-09-30"))));

        assertThat(map.status(YearMonth.of(2026, 2))).isEqualTo(Coverage.NONE);
        assertThat(map.status(YearMonth.of(2026, 3))).isEqualTo(Coverage.PARTIAL);
        assertThat(map.partialAccounts(YearMonth.of(2026, 3))).as("the others aren't expected yet")
                .containsExactly(APEX);
        for (int month = 4; month <= 9; month++) {
            assertThat(map.status(YearMonth.of(2026, month))).as("2026-%02d", month).isEqualTo(Coverage.COMPLETE);
        }
        assertThat(map.status(YearMonth.of(2026, 10))).isEqualTo(Coverage.PARTIAL);
        assertThat(map.partialAccounts(YearMonth.of(2026, 10))).containsExactly(APEX, CHECKING, SAVINGS, SUMMIT);
        assertThat(map.status(YearMonth.of(2026, 11))).isEqualTo(Coverage.NONE);

        assertThat(map.lastCoveredDay()).contains(LocalDate.parse("2026-10-14"));
        assertThat(map.latestMonth()).contains(YearMonth.of(2026, 10));
        assertThat(map.latestCompleteMonth()).contains(YearMonth.of(2026, 9));
        assertThat(map.gaps(CHECKING)).containsExactly(span("2026-10-01", "2026-10-14"));
        assertThat(map.gaps(APEX)).isEmpty();
    }

    @Test
    void oneAccountsStatusIsItsOwnDays() {
        CoverageMap map = new CoverageMap(Map.of(APEX, List.of(span("2026-03-15", "2026-10-14"))));

        assertThat(map.status(YearMonth.of(2026, 3), APEX)).isEqualTo(Coverage.PARTIAL);
        assertThat(map.status(YearMonth.of(2026, 4), APEX)).isEqualTo(Coverage.COMPLETE);
        assertThat(map.status(YearMonth.of(2026, 11), APEX)).isEqualTo(Coverage.NONE);
        assertThat(map.status(YearMonth.of(2026, 4), CHECKING)).as("an account without statements")
                .isEqualTo(Coverage.NONE);
    }

    /** A missing statement in one account makes the household month partial; in every account, it is NONE. */
    @Test
    void gapsInsideTheData() {
        CoverageMap map = new CoverageMap(Map.of(
                CHECKING, List.of(span("2026-01-01", "2026-01-31"), span("2026-03-01", "2026-04-30")),
                SAVINGS, List.of(span("2026-01-01", "2026-04-30"))));

        assertThat(map.status(YearMonth.of(2026, 2))).isEqualTo(Coverage.PARTIAL);
        assertThat(map.partialAccounts(YearMonth.of(2026, 2))).containsExactly(CHECKING);
        assertThat(map.status(YearMonth.of(2026, 2), CHECKING)).isEqualTo(Coverage.NONE);
        assertThat(map.gaps(CHECKING)).containsExactly(span("2026-02-01", "2026-02-28"));

        CoverageMap bothMissing = new CoverageMap(Map.of(
                CHECKING, List.of(span("2026-01-01", "2026-01-31"), span("2026-03-01", "2026-03-31")),
                SAVINGS, List.of(span("2026-01-01", "2026-01-31"), span("2026-03-01", "2026-03-31"))));
        assertThat(bothMissing.status(YearMonth.of(2026, 2))).isEqualTo(Coverage.NONE);
        assertThat(bothMissing.latestCompleteMonth()).contains(YearMonth.of(2026, 3));
    }

    /** One covered day short of the month is partial; February's length is the calendar's. */
    @Test
    void completeMeansEveryDayOfTheMonth() {
        CoverageMap leap = new CoverageMap(Map.of(CHECKING, List.of(span("2028-02-01", "2028-02-28"))));
        CoverageMap full = new CoverageMap(Map.of(CHECKING, List.of(span("2028-02-01", "2028-02-29"))));

        assertThat(leap.status(YearMonth.of(2028, 2))).isEqualTo(Coverage.PARTIAL);
        assertThat(full.status(YearMonth.of(2028, 2))).isEqualTo(Coverage.COMPLETE);
    }

    /**
     * "Expected accounts" (step 3): an account is expected from its first statement to the last covered day, or to its
     * closing day. Savings opens in April and checking closes on 2026-03-31: neither makes a month outside its life
     * partial. Without the closing date, checking's missing April to June would make those months partial.
     */
    @Test
    void anAccountOpenedOrClosedMidRangeIsExpectedOnlyInItsLife() {
        Map<Long, List<DateSpan>> spans = Map.of(
                CHECKING, List.of(span("2026-01-01", "2026-03-31")),
                SAVINGS, List.of(span("2026-04-01", "2026-06-30")),
                SUMMIT, List.of(span("2026-01-01", "2026-06-30")));
        CoverageMap open = new CoverageMap(spans);
        CoverageMap closed = new CoverageMap(spans, Map.of(CHECKING, LocalDate.parse("2026-03-31")));

        for (int month = 1; month <= 3; month++) {
            assertThat(closed.status(YearMonth.of(2026, month))).as("savings isn't expected before April")
                    .isEqualTo(Coverage.COMPLETE);
        }
        for (int month = 4; month <= 6; month++) {
            assertThat(open.status(YearMonth.of(2026, month))).as("still open: its missing months count")
                    .isEqualTo(Coverage.PARTIAL);
            assertThat(closed.status(YearMonth.of(2026, month))).as("closed: not expected after March")
                    .isEqualTo(Coverage.COMPLETE);
        }
        assertThat(open.gaps(CHECKING)).containsExactly(span("2026-04-01", "2026-06-30"));
        assertThat(closed.gaps(CHECKING)).isEmpty();
        assertThat(closed.latestCompleteMonth()).contains(YearMonth.of(2026, 6));
        assertThat(closed.status(YearMonth.of(2026, 4), CHECKING)).isEqualTo(Coverage.NONE);
    }

    /**
     * Closed mid-month: the closing month needs its days only up to {@code closed_on}, because that date is known. A
     * gap before it still counts. An opening date isn't known, so the month an account starts in needs every day.
     */
    @Test
    void theClosingMonthNeedsItsDaysUpToTheClosingDay() {
        Map<Long, List<DateSpan>> spans = Map.of(
                CHECKING, List.of(span("2026-01-01", "2026-03-15")),
                SUMMIT, List.of(span("2026-01-15", "2026-04-30")));

        CoverageMap closedOnTheLastStatementDay = new CoverageMap(spans,
                Map.of(CHECKING, LocalDate.parse("2026-03-15")));
        assertThat(closedOnTheLastStatementDay.status(YearMonth.of(2026, 3))).isEqualTo(Coverage.COMPLETE);
        assertThat(closedOnTheLastStatementDay.status(YearMonth.of(2026, 3), CHECKING)).isEqualTo(Coverage.COMPLETE);
        assertThat(closedOnTheLastStatementDay.status(YearMonth.of(2026, 1))).as("the card opens on the 15th")
                .isEqualTo(Coverage.PARTIAL);

        CoverageMap closedLater = new CoverageMap(spans, Map.of(CHECKING, LocalDate.parse("2026-03-20")));
        assertThat(closedLater.status(YearMonth.of(2026, 3))).as("the 16th to the 20th are missing")
                .isEqualTo(Coverage.PARTIAL);
        assertThat(closedLater.gaps(CHECKING)).containsExactly(span("2026-03-16", "2026-03-20"));
        assertThat(closedLater.status(YearMonth.of(2026, 4))).isEqualTo(Coverage.COMPLETE);
    }

    @Test
    void withoutStatementsThereIsNoLatestMonth() {
        CoverageMap empty = new CoverageMap(Map.of(CHECKING, List.of()));

        assertThat(empty.isEmpty()).isTrue();
        assertThat(empty.latestMonth()).isEqualTo(Optional.empty());
        assertThat(empty.latestCompleteMonth()).isEqualTo(Optional.empty());
        assertThat(empty.status(YearMonth.of(2026, 1))).isEqualTo(Coverage.NONE);
        assertThat(empty.firstDay(CHECKING)).isNull();
        assertThat(empty.gaps(CHECKING)).isEmpty();
    }

    private static DateSpan span(String start, String end) {
        return new DateSpan(LocalDate.parse(start), LocalDate.parse(end));
    }

    /**
     * Ten years are ten years of months (docs/plans/phase-10.md §16.1): the list the month picker reads has no
     * 24-month limit, and a month between two statements that none covers is listed as {@code NONE}.
     */
    @Test
    void everyMonthFromTheFirstToTheLastIsListedHoweverManyYears() {
        CoverageMap map = new CoverageMap(Map.of(
                CHECKING, List.of(span("2016-10-01", "2019-02-28"), span("2019-05-01", "2026-09-30")),
                APEX, List.of(span("2016-10-15", "2026-10-14"))));

        Map<YearMonth, Coverage> months = map.months();

        assertThat(months).hasSize(121);
        assertThat(months.keySet()).first().isEqualTo(YearMonth.of(2016, 10));
        assertThat(months.keySet()).last().isEqualTo(YearMonth.of(2026, 10));
        assertThat(List.copyOf(months.keySet())).as("oldest first, none left out").isSorted().doesNotHaveDuplicates();
        assertThat(months).containsEntry(YearMonth.of(2016, 10), Coverage.PARTIAL)
                .containsEntry(YearMonth.of(2016, 11), Coverage.COMPLETE)
                .containsEntry(YearMonth.of(2019, 3), Coverage.PARTIAL)
                .containsEntry(YearMonth.of(2024, 10), Coverage.COMPLETE)
                .containsEntry(YearMonth.of(2026, 10), Coverage.PARTIAL);
        months.forEach((month, coverage) -> assertThat(coverage).as("%s", month).isEqualTo(map.status(month)));
    }

    @Test
    void aMonthNoStatementCoversIsListedAsNone() {
        CoverageMap map = new CoverageMap(Map.of(
                CHECKING, List.of(span("2020-01-01", "2020-01-31"), span("2020-04-01", "2020-04-30"))));

        assertThat(map.months()).containsExactly(
                Map.entry(YearMonth.of(2020, 1), Coverage.COMPLETE),
                Map.entry(YearMonth.of(2020, 2), Coverage.NONE),
                Map.entry(YearMonth.of(2020, 3), Coverage.NONE),
                Map.entry(YearMonth.of(2020, 4), Coverage.COMPLETE));
    }

    @Test
    void withoutStatementsThereAreNoMonths() {
        assertThat(new CoverageMap(Map.of()).months()).isEmpty();
    }
}
