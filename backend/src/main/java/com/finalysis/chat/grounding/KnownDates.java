package com.finalysis.chat.grounding;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;

/**
 * The dates an answer may state (docs/plans/phase-10.md §17.5, parts E1 and E2): those of this turn's tool results,
 * the context block's (today, and the first and latest months with data) and the question's own. A date in an answer
 * must be one of them, to the precision it is written at.
 * <ul>
 *   <li><b>A day</b> ("June 1, 2019") must be a date a result, the context block or the question gave; or the first
 *       or last day of a month one of them named, or of a year a result's row is for ("from January 1, 2019").</li>
 *   <li><b>A month</b> ("June 2019") must be a month one of them named; a month a result's own {@code from} and
 *       {@code to} cover; the month of a date they gave; one of the six months before a month a result named, or the
 *       same month a year earlier (what "the previous month", a trailing average and "the same month last year" are
 *       about); or the first or last month of a year a result's row is for.</li>
 *   <li><b>A bare year</b> is a figure to {@link FigureExtractor}: the years of all of the above ground it, as the
 *       question's numbers do.</li>
 * </ul>
 * It catches a date no result gave. It does not catch a real date said about the wrong thing: the mortgage's first
 * payment given as the rent's passes, since both are in the results.
 */
final class KnownDates {

    /** How many months before a month a result named are grounded with it. */
    static final int MONTHS_BEFORE = 6;

    private final Set<LocalDate> days = new HashSet<>();
    private final Set<YearMonth> months = new HashSet<>();
    private final Set<YearMonth> near = new HashSet<>();
    private final Set<Integer> rowYears = new HashSet<>();

    void day(LocalDate day) {
        days.add(day);
    }

    /** A month the context block or the question named. */
    void month(YearMonth month) {
        months.add(month);
    }

    /** A month a result named: the months it is compared with come with it. */
    void resultMonth(YearMonth month) {
        months.add(month);
        for (int i = 1; i <= MONTHS_BEFORE; i++) {
            near.add(month.minusMonths(i));
        }
        near.add(month.minusYears(1));
    }

    /** Every month from one to another that a result covers; nothing when reversed or absurdly long. */
    void span(YearMonth from, YearMonth to) {
        if (from.isAfter(to) || from.plusYears(40).isBefore(to)) {
            return;
        }
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            months.add(month);
        }
    }

    /** A year a result's row is for. */
    void rowYear(int year) {
        rowYears.add(year);
    }

    /** Today: the month and the year before it are what "last month" and "last year" resolve to. */
    void today(LocalDate today) {
        days.add(today);
        months.add(YearMonth.from(today));
        months.add(YearMonth.from(today).minusMonths(1));
        rowYears.add(today.getYear() - 1);
    }

    boolean hasDay(LocalDate day) {
        YearMonth month = YearMonth.from(day);
        boolean edgeOfMonth = day.getDayOfMonth() == 1 || day.equals(month.atEndOfMonth());
        boolean edgeOfYear = day.getDayOfYear() == 1 || (day.getMonthValue() == 12 && day.getDayOfMonth() == 31);
        return days.contains(day) || edgeOfMonth && months.contains(month)
                || edgeOfYear && rowYears.contains(day.getYear());
    }

    boolean hasMonth(YearMonth month) {
        return months.contains(month) || near.contains(month)
                || days.stream().anyMatch(day -> YearMonth.from(day).equals(month))
                || (month.getMonthValue() == 1 || month.getMonthValue() == 12) && rowYears.contains(month.getYear());
    }

    /** Every year a known date is in. */
    Set<Integer> years() {
        Set<Integer> years = new HashSet<>(rowYears);
        days.forEach(day -> years.add(day.getYear()));
        months.forEach(month -> years.add(month.getYear()));
        return years;
    }
}
