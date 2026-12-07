package com.finalysis.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.AnalyticsFixture.Loaded;
import com.finalysis.analytics.YearlyTotalsResponse.Year;
import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import com.finalysis.api.NotFoundException;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link YearlyTotalsService} (docs/plans/phase-10.md §15.2 c) on the analytics fixture: December 2025 to April 2026,
 * so two calendar years, both partial. Expected figures are added by hand from {@code expected-month-totals.csv}
 * (2026: income 3001.10 + 3001.25 + 3001.30 + 3026.40 = 12030.05; spending 1849.99 + 1687.98 + 1809.48 + 2429.99 =
 * 7777.44; net 4252.61. 2025: December's 79.99 spent). The month totals and the comparison are used only to show the
 * years agree with them. Ten years, full years and the highest year are {@code Edition2WindowTest}'s.
 */
@IntegrationTest
@AutoConfigureMockMvc
class YearlyTotalsTest {

    private static final Optional<Integer> NO_YEAR = Optional.empty();
    private static final Optional<Long> NO_ID = Optional.empty();
    private static final List<List<String>> NO_MERCHANT = List.of();
    private static final List<List<String>> DINER = List.of(List.of("FIXTURE DINER"));

    private final MockMvc mockMvc;
    private final ImportTestSupport support;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbc;
    private final YearlyTotalsService years;
    private final MonthlyTotalsService months;
    private final ComparisonService comparison;
    private final DrillDownService drillDown;

    YearlyTotalsTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper,
                     YearlyTotalsService years, MonthlyTotalsService months, ComparisonService comparison,
                     DrillDownService drillDown) {
        this.mockMvc = mockMvc;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.jsonMapper = jsonMapper;
        this.jdbc = jdbc;
        this.years = years;
        this.months = months;
        this.comparison = comparison;
        this.drillDown = drillDown;
    }

    @AfterEach
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    private Loaded load() throws Exception {
        return new AnalyticsFixture(support, jdbc, jsonMapper).load();
    }

    @Test
    void twoYearsByHandAndTheirTotalSummedByTheService() throws Exception {
        load();

        YearlyTotalsResponse r = years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, NO_MERCHANT);

        assertThat(r.fromYear()).isEqualTo(2025);
        assertThat(r.toYear()).isEqualTo(2026);
        assertThat(r.years()).extracting(Year::year).containsExactly(2025, 2026);
        Year y2025 = r.years().get(0);
        assertThat(y2025.spent()).isEqualByComparingTo("79.99");
        assertThat(y2025.received()).isEqualByComparingTo("0.00");
        assertThat(y2025.net()).isEqualByComparingTo("-79.99");
        assertThat(y2025.monthsWithData()).isEqualTo(1);
        Year y2026 = r.years().get(1);
        assertThat(y2026.spent()).isEqualByComparingTo("7777.44");
        assertThat(y2026.received()).isEqualByComparingTo("12030.05");
        assertThat(y2026.net()).isEqualByComparingTo("4252.61");
        assertThat(y2026.monthsWithData()).isEqualTo(4);
        assertThat(r.total().spent()).isEqualByComparingTo("7857.43");
        assertThat(r.total().received()).isEqualByComparingTo("12030.05");
        assertThat(r.total().net()).isEqualByComparingTo("4172.62");
        assertThat(r.total().count()).isEqualTo(y2025.count() + y2026.count());
        assertThat(y2026.spent().scale()).isEqualTo(2);
    }

    @Test
    void aYearEqualsItsMonthTotalsAndTheComparisonsFigureForIt() throws Exception {
        load();
        YearlyTotalsResponse r = years.years(Optional.of(2026), Optional.of(2026), NO_ID, NO_ID, NO_MERCHANT);
        Year year = r.years().getFirst();

        List<MonthTotals> totals = months.months(Optional.of(YearMonth.of(2026, 1)),
                Optional.of(YearMonth.of(2026, 12)), NO_ID).months();
        assertThat(year.spent()).isEqualByComparingTo(totals.stream().map(MonthTotals::spending)
                .reduce(BigDecimal.ZERO, BigDecimal::add).negate());
        assertThat(year.received()).isEqualByComparingTo(totals.stream().map(MonthTotals::income)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertThat(year.net()).isEqualByComparingTo(totals.stream().map(MonthTotals::net)
                .reduce(BigDecimal.ZERO, BigDecimal::add));

        MonthRange whole = new MonthRange(YearMonth.of(2026, 1), YearMonth.of(2026, 12));
        MonthRange before = new MonthRange(YearMonth.of(2025, 1), YearMonth.of(2025, 12));
        assertThat(year.spent()).isEqualByComparingTo(comparison.compare(ComparisonMeasure.SPENDING, Optional.empty(),
                Optional.empty(), whole, before).a().value());
        assertThat(r.total().spent()).as("one year: the total is the year").isEqualByComparingTo(year.spent());
    }

    /** Every figure is its drill-down's: spent the spending rows' net negated, received the income rows' net. */
    @Test
    void aYearsFiguresAreTheDrillDownsTotalsForTheSameFilters() throws Exception {
        Loaded loaded = load();
        long card = loaded.accounts().get(AnalyticsFixture.CARD);
        long dining = jdbc.queryForObject("SELECT id FROM category WHERE name = 'Dining'", Long.class);

        for (YearlyTotalsService.Parts parts : List.of(
                YearlyTotalsService.parts(NO_ID, NO_ID, List.of()),
                YearlyTotalsService.parts(Optional.of(card), NO_ID, List.of()),
                YearlyTotalsService.parts(NO_ID, Optional.of(dining), List.of()),
                YearlyTotalsService.parts(NO_ID, NO_ID, List.of("FIXTURE DINER")),
                YearlyTotalsService.parts(NO_ID, NO_ID, List.of("FIXTURE DINER", "STREAMCO", "FIXTURE GROCER")))) {
            DrillDownFilter first = parts.spent().getFirst();
            // each merchant its own entry: the service sums them in one query, the parts list one filter each
            List<List<String>> merchants = parts.spent().stream().map(DrillDownFilter::merchant)
                    .flatMap(Optional::stream).map(List::of).toList();
            Year year = years.years(Optional.of(2026), Optional.of(2026), first.accountId(), first.categoryId(),
                    merchants).years().getFirst();
            BigDecimal spent = BigDecimal.ZERO;
            BigDecimal received = BigDecimal.ZERO;
            int count = 0;
            for (DrillDownFilter part : parts.spent()) {
                MoneyFlow rows = rows(part);
                spent = spent.subtract(rows.net());
                count += rows.count();
            }
            for (DrillDownFilter part : parts.received()) {
                MoneyFlow rows = rows(part);
                received = received.add(rows.net());
                count += rows.count();
            }
            assertThat(year.spent()).as("spent, %s", first).isEqualByComparingTo(spent);
            assertThat(year.received()).as("received, %s", first).isEqualByComparingTo(received);
            assertThat(year.net()).isEqualByComparingTo(received.subtract(spent));
            assertThat(year.count()).isEqualTo(count);
        }
        Year diner = years.years(Optional.of(2026), Optional.of(2026), NO_ID, NO_ID, DINER).years().getFirst();
        assertThat(diner.spent()).as("a merchant's spending").isPositive();
        Year cardYear = years.years(Optional.of(2026), Optional.of(2026), Optional.of(card), NO_ID, NO_MERCHANT)
                .years().getFirst();
        assertThat(cardYear.spent()).isPositive().isLessThan(new BigDecimal("7777.44"));
    }

    private MoneyFlow rows(DrillDownFilter part) {
        return drillDown.transactionsOverAnyRange(new DrillDownFilter(Optional.empty(),
                Optional.of(YearMonth.of(2026, 1)), Optional.of(YearMonth.of(2026, 12)), part.bucket(),
                part.measure(), part.accountId(), part.categoryId(), part.merchant(), false, 0, 1)).total();
    }

    /**
     * Step 10-12a (docs/plans/phase-10.md §17.3): several merchants are one sum in each row, made by the query over
     * all of them, and each merchant's own total is beside it. By hand from the fixture's card lines: the diner's
     * eight charges are 465.00 and the stream's four 41.46; the diner's first (40.00) and the stream's first (9.99)
     * are in December 2025.
     */
    @Test
    void severalMerchantsAreOneSumAYearAndEachHasItsOwnTotal() throws Exception {
        load();

        YearlyTotalsResponse r = years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID,
                List.of(List.of("FIXTURE DINER"), List.of("STREAMCO")));

        assertThat(r.years()).extracting(Year::year).containsExactly(2025, 2026);
        assertThat(r.years().get(0).spent()).isEqualByComparingTo("49.99");
        assertThat(r.years().get(0).count()).isEqualTo(2);
        assertThat(r.years().get(1).spent()).isEqualByComparingTo("456.47");
        assertThat(r.years().get(1).count()).isEqualTo(10);
        assertThat(r.total().spent()).isEqualByComparingTo("506.46");
        assertThat(r.total().received()).isEqualByComparingTo("0.00");
        assertThat(r.total().net()).isEqualByComparingTo("-506.46");
        assertThat(r.total().count()).isEqualTo(12);
        assertThat(r.merchants()).extracting(YearlyTotalsResponse.Merchant::names)
                .containsExactly(List.of("FIXTURE DINER"), List.of("STREAMCO"));
        assertThat(r.merchants().get(0).total().spent()).isEqualByComparingTo("465.00");
        assertThat(r.merchants().get(1).total().spent()).isEqualByComparingTo("41.46");

        // two stored names counted as one merchant: one entry, the same sum
        YearlyTotalsResponse grouped = years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID,
                List.of(List.of("FIXTURE DINER", "STREAMCO")));
        assertThat(grouped.total()).isEqualTo(r.total());
        assertThat(grouped.merchants()).singleElement()
                .satisfies(m -> assertThat(m.total()).isEqualTo(r.total()));

        // without a merchant there is no list, and one that is not in the data is zeros, not an error
        assertThat(years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, NO_MERCHANT).merchants()).isEmpty();
        assertThat(years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, List.of(List.of("NO SUCH PLACE"))).total().count())
                .isZero();

        mockMvc.perform(get("/api/analytics/years").param("merchant", "FIXTURE DINER").param("merchant", "STREAMCO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total.spent").value("506.46"))
                .andExpect(jsonPath("$.merchants.length()").value(2))
                .andExpect(jsonPath("$.merchants[0].names[0]").value("FIXTURE DINER"))
                .andExpect(jsonPath("$.merchants[0].total.spent").value("465.00"))
                .andExpect(jsonPath("$.merchants[1].total.spent").value("41.46"));
        mockMvc.perform(get("/api/analytics/years").param("merchant", "STREAMCO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total.spent").value("41.46"));
    }

    @Test
    void aPartialYearIsCountedByItsMonthsAndLeftOutOfTheHighestYears() throws Exception {
        load();

        YearlyTotalsResponse r = years.years(Optional.of(2024), Optional.of(2027), NO_ID, NO_ID, NO_MERCHANT);

        assertThat(r.years()).extracting(Year::year).containsExactly(2024, 2025, 2026, 2027);
        assertThat(r.years()).extracting(Year::monthsWithData).containsExactly(0, 1, 4, 0);
        assertThat(r.years().getFirst().spent()).isEqualByComparingTo("0.00");
        assertThat(r.partialYears()).as("no year of the fixture has twelve months").containsExactly(2024, 2025, 2026, 2027);
        assertThat(r.highestSpentYear()).as("no full year to name").isNull();
        assertThat(r.highestReceivedYear()).isNull();
        assertThat(r.total().spent()).as("years outside the data add nothing").isEqualByComparingTo("7857.43");
    }

    @Test
    void theRangeIsBoundedByYearsNotMonths() throws Exception {
        load();

        assertThat(years.years(Optional.of(2000), Optional.of(2029), NO_ID, NO_ID, NO_MERCHANT).years())
                .as("thirty years, 360 months: one row each").hasSize(YearlyTotalsService.MAX_YEARS);
        assertInvalid(() -> years.years(Optional.of(2000), Optional.of(2030), NO_ID, NO_ID, NO_MERCHANT), "toYear");
        assertInvalid(() -> years.years(Optional.of(2027), Optional.of(2026), NO_ID, NO_ID, NO_MERCHANT), "toYear");
        assertInvalid(() -> years.years(Optional.of(1999), NO_YEAR, NO_ID, NO_ID, NO_MERCHANT), "fromYear");
        assertInvalid(() -> years.years(NO_YEAR, Optional.of(2100), NO_ID, NO_ID, NO_MERCHANT), "toYear");
        assertInvalid(() -> years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, List.of(List.of(" "))), "merchant");
        assertInvalid(() -> years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, List.of(List.of())), "merchant");
        assertInvalid(() -> years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID,
                List.of(List.of("FIXTURE DINER"), List.of("FIXTURE DINER"))), "merchant");
        assertInvalid(() -> years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, java.util.stream.IntStream
                .rangeClosed(0, YearlyTotalsService.MAX_MERCHANTS).mapToObj(i -> List.of("M" + i)).toList()),
                "merchant");
        long dining = jdbc.queryForObject("SELECT id FROM category WHERE name = 'Dining'", Long.class);
        assertInvalid(() -> years.years(NO_YEAR, NO_YEAR, NO_ID, Optional.of(dining), DINER), "merchant");
        long unknown = jdbc.queryForObject("SELECT max(id) + 1000 FROM account", Long.class);
        assertThatThrownBy(() -> years.years(NO_YEAR, NO_YEAR, Optional.of(unknown), NO_ID, NO_MERCHANT))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void withoutStatementsThereAreNoYears() {
        YearlyTotalsResponse r = years.years(NO_YEAR, NO_YEAR, NO_ID, NO_ID, NO_MERCHANT);

        assertThat(r.years()).isEmpty();
        assertThat(r.fromYear()).isNull();
        assertThat(r.total()).isNull();
        assertThat(r.partialYears()).isEmpty();
    }

    @Test
    void theEndpointReturnsTheSameAndRefusesWhatTheServiceRefuses() throws Exception {
        load();

        mockMvc.perform(get("/api/analytics/years"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromYear").value(2025))
                .andExpect(jsonPath("$.years.length()").value(2))
                .andExpect(jsonPath("$.years[1].year").value(2026))
                .andExpect(jsonPath("$.years[1].spent").value("7777.44"))
                .andExpect(jsonPath("$.years[1].received").value("12030.05"))
                .andExpect(jsonPath("$.years[1].monthsWithData").value(4))
                .andExpect(jsonPath("$.total.net").value("4172.62"))
                .andExpect(jsonPath("$.highestSpentYear").doesNotExist())
                .andExpect(jsonPath("$.partialYears.length()").value(2));
        mockMvc.perform(get("/api/analytics/years").param("fromYear", "2000").param("toYear", "2030"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("toYear"))
                .andExpect(jsonPath("$.errors[0].message").value("the range must be at most 30 years, both ends included"));
        mockMvc.perform(get("/api/analytics/years").param("categoryId", "999999"))
                .andExpect(status().isNotFound());
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String field) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InvalidRequestException.class, e ->
                assertThat(e.getErrors()).extracting(InvalidField::field).containsExactly(field));
    }
}
