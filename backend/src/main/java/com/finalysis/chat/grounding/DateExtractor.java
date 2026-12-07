package com.finalysis.chat.grounding;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The full dates an answer states (docs/plans/phase-10.md §17.1, part A4), pure Java: {@code 2019-06-01},
 * {@code June 1, 2019}, {@code Jun 1st 2019}, {@code 1 June 2019}, {@code 6/1/2019} (month first, as the app's own
 * dates read). They are the dates {@link FigureExtractor} masks so they are not taken for figures; here they are read
 * for what they say. A date without a year and anything that is no calendar day (February 30) are not found. A
 * month with its year ({@code June 2019}, {@code 2019-06}) is found apart ({@link #months}, step 10-12b). Read on the answer's {@link AsciiForms} copy, so positions are the answer's own.
 */
final class DateExtractor {

    /** One date and where it is written. */
    record Found(LocalDate date, int start, int end) {
    }

    /** One month ({@code June 2019}, {@code 2019-06}) and where it is written; never part of a full date. */
    record FoundMonth(YearMonth month, int start, int end) {
    }

    private static final String NAME = "(?<name>" + FigureExtractor.MONTH_NAME + ")";
    private static final String ORDINAL = "(?:st|nd|rd|th)?";
    private static final Pattern ISO = Pattern.compile(
            "(?<!\\d)(?<year>\\d{4})-(?<month>\\d{2})-(?<day>\\d{2})(?!\\d)");
    private static final Pattern SLASH = Pattern.compile(
            "(?<!\\d)(?<month>\\d{1,2})/(?<day>\\d{1,2})/(?<year>\\d{4})(?!\\d)");
    private static final Pattern MONTH_DAY = Pattern.compile("(?i)\\b" + NAME + "\\s+(?<day>\\d{1,2})" + ORDINAL
            + ",?\\s+(?<year>20\\d{2})(?!\\d)");
    private static final Pattern DAY_MONTH = Pattern.compile("(?i)(?<!\\d)(?<day>\\d{1,2})" + ORDINAL
            + "\\s+(?:of\\s+)?" + NAME + ",?\\s+(?<year>20\\d{2})(?!\\d)");

    private static final Pattern MONTH_YEAR = Pattern.compile("(?i)\\b" + NAME
            + ",?\\s+(?:of\\s+)?(?<year>20\\d{2})(?!\\d)");
    private static final Pattern ISO_MONTH = Pattern.compile(
            "(?<![\\d-])(?<year>20\\d{2})-(?<month>0[1-9]|1[0-2])(?![\\d-])");

    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep",
            "oct", "nov", "dec");

    private DateExtractor() {
    }

    /** The dates of a text, in the order written. */
    static List<Found> dates(String text) {
        String ascii = AsciiForms.string(text);
        List<Found> found = new ArrayList<>();
        for (Pattern pattern : List.of(ISO, SLASH, MONTH_DAY, DAY_MONTH)) {
            Matcher m = pattern.matcher(ascii);
            while (m.find()) {
                int month = pattern == ISO || pattern == SLASH ? Integer.parseInt(m.group("month"))
                        : MONTHS.indexOf(m.group("name").substring(0, 3).toLowerCase(Locale.ROOT)) + 1;
                try {
                    found.add(new Found(LocalDate.of(Integer.parseInt(m.group("year")), month,
                            Integer.parseInt(m.group("day"))), m.start(), m.end()));
                } catch (DateTimeException e) {
                    // no such day: not a date
                }
            }
        }
        found.sort(Comparator.comparingInt(Found::start));
        return List.copyOf(found);
    }

    /** The months of a text, in the order written: a month name with its year, or {@code yyyy-MM}. */
    static List<FoundMonth> months(String text) {
        String ascii = AsciiForms.string(text);
        List<Found> days = dates(text);
        List<FoundMonth> found = new ArrayList<>();
        for (Pattern pattern : List.of(MONTH_YEAR, ISO_MONTH)) {
            Matcher m = pattern.matcher(ascii);
            while (m.find()) {
                int start = m.start();
                int end = m.end();
                if (days.stream().anyMatch(day -> start < day.end() && day.start() < end)) {
                    continue; // "1 June 2019" is a day
                }
                int month = pattern == ISO_MONTH ? Integer.parseInt(m.group("month"))
                        : MONTHS.indexOf(m.group("name").substring(0, 3).toLowerCase(Locale.ROOT)) + 1;
                found.add(new FoundMonth(YearMonth.of(Integer.parseInt(m.group("year")), month), start, end));
            }
        }
        found.sort(Comparator.comparingInt(FoundMonth::start));
        return List.copyOf(found);
    }
}
