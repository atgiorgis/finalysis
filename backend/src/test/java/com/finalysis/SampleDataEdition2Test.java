package com.finalysis;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.SampleEdition2;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Edition 2 of the synthetic sample data (docs/plans/phase-10.md §14), as {@code scripts/gen-sample-data.py} writes
 * it: the counts, every balance from one month to the next, the last six months identical to edition 1, and the
 * events the multi-year questions are about. No database: {@code SampleEdition2ImportTest} imports it.
 */
@Tag(BuildLevels.SLOW)
class SampleDataEdition2Test {

    private static final Path EDITION_1 = ImportTestSupport.SAMPLE_DATA;
    private static final LocalDate WINDOW = LocalDate.of(2026, 4, 1);
    private static final Set<String> CATEGORIES = Set.of("Dining", "Groceries", "Health", "Housing", "Shopping",
            "Subscriptions", "Transportation", "Utilities", "Income", "Interest", "Transfer", "Bank Fees", "Cash & ATM",
            "Mortgage", "HOA & Condo Fees", "Tolls", "Person-to-Person Out", "Person-to-Person In", "Refunds & Rebates");
    /** Words of edition 1's merchants that dev questions total over all the data (d-s01, d-s02, d-s04, d-s05, d-s08). */
    private static final List<String> RESERVED = List.of("LYFT", "UBER", "DOORDASH", "CVS", "CHIPOTLE", "SKYWAVE",
            "PHARMACY");

    /** file, account, date, description, amount, category, transfer, anomaly */
    private static final List<String[]> KEY = SampleEdition2.answerKey();
    private static final List<String[]> MANIFEST = SampleEdition2.manifest();

    @Test
    void tenYearsSixAccountsAboutTenThousandTransactions() {
        Map<String, String> lock = SampleEdition2.lock();

        assertThat(KEY).hasSize(Integer.parseInt(lock.get("transactions")));
        assertThat(KEY.size()).as("10,000 within 1%").isBetween(9_900, 10_100);
        assertThat(MANIFEST).hasSize(Integer.parseInt(lock.get("statements")));
        assertThat(SampleEdition2.accounts()).extracting(c -> c[0]).containsExactly("northfield-checking",
                "northfield-savings", "apex-visa", "summit-card", "harborline-joint", "crestline-card");
        Set<YearMonth> months = KEY.stream().map(c -> YearMonth.from(LocalDate.parse(c[2])))
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(months).hasSize(120).contains(YearMonth.of(2016, 10), YearMonth.of(2026, 9));
        assertThat(KEY).allSatisfy(c -> assertThat(CATEGORIES).contains(c[5]));
        assertThat(KEY).allSatisfy(c -> assertThat(c[3]).doesNotContain("\"").isNotBlank());
        assertThat(Integer.parseInt(lock.get("merchants"))).as("about 200 merchants").isBetween(170, 230);
    }

    @Test
    void theSameSeedGivesTheSameBytesAndAnotherSeedDoesNot(@TempDir Path temp) {
        String sha = SampleEdition2.lock().get("sha256");

        assertThat(SampleEdition2.run(temp.resolve("again"))).contains("SHA-256 " + sha).contains("Matches the lock.");
        assertThat(SampleEdition2.run(temp.resolve("other"), "--seed", "7", "--no-check")).contains("SHA-256 ")
                .doesNotContain(sha);
    }

    @Test
    void everyBalanceCarriesFromOneMonthToTheNext() throws IOException {
        Map<String, List<String[]>> byAccount = new LinkedHashMap<>();
        MANIFEST.forEach(entry -> byAccount.computeIfAbsent(entry[1], a -> new ArrayList<>()).add(entry));
        Map<String, List<String[]>> keyByFile = KEY.stream().collect(Collectors.groupingBy(c -> c[0]));
        assertThat(byAccount).hasSize(6);

        for (Map.Entry<String, List<String[]>> account : byAccount.entrySet()) {
            List<String[]> statements = account.getValue();
            for (int i = 0; i < statements.size(); i++) {
                String[] entry = statements.get(i);
                BigDecimal opening = new BigDecimal(entry[4]);
                BigDecimal closing = new BigDecimal(entry[5]);
                if (i > 0) {
                    assertThat(opening).as("%s opens where the month before closed", entry[0])
                            .isEqualByComparingTo(statements.get(i - 1)[5]);
                    assertThat(LocalDate.parse(entry[2])).as("%s follows the month before", entry[0])
                            .isEqualTo(LocalDate.parse(statements.get(i - 1)[3]).plusDays(1));
                }
                BigDecimal moved = keyByFile.get(entry[0]).stream().map(c -> new BigDecimal(c[4]))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                assertThat(opening.add(moved)).as("%s: opening plus its rows is its closing", entry[0])
                        .isEqualByComparingTo(closing);
                printedBalances(entry, opening, closing);
            }
        }
        // The two closed accounts end on nothing, each with a last transfer.
        for (String closed : List.of("harborline-joint", "crestline-card")) {
            assertThat(byAccount.get(closed).getLast()[5]).as(closed).isEqualTo("0.00");
            String[] last = KEY.stream().filter(c -> c[1].equals(closed)).reduce((a, b) -> b).orElseThrow();
            assertThat(last[6]).as("%s ends with a transfer: %s", closed, last[3]).isEqualTo("true");
            assertThat(LocalDate.parse(last[2])).isBefore(WINDOW);
        }
    }

    /** A bank account prints a running balance: every row's is the one before plus the row, never below zero. */
    private static void printedBalances(String[] entry, BigDecimal opening, BigDecimal closing) throws IOException {
        List<String> lines = Files.readAllLines(SampleEdition2.directory().resolve(entry[0]));
        if (!lines.getFirst().equals("Date,Description,Debit,Credit,Balance")) {
            return;
        }
        BigDecimal balance = opening;
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",", -1);
            BigDecimal amount = cells[2].isEmpty() ? new BigDecimal(cells[3]) : new BigDecimal(cells[2]).negate();
            balance = balance.add(amount);
            assertThat(new BigDecimal(cells[4])).as("%s: %s", entry[0], line).isEqualByComparingTo(balance);
            assertThat(balance.signum()).as("%s is never overdrawn: %s", entry[0], line).isNotNegative();
        }
        assertThat(balance).isEqualByComparingTo(closing);
    }

    @Test
    void theLastSixMonthsAreEdition1ByteForByte() throws IOException {
        List<String> manifest1 = Files.readAllLines(EDITION_1.resolve("statements-manifest.csv")).stream().skip(1)
                .filter(line -> line.startsWith("statements/")).toList();
        List<String> key1 = Files.readAllLines(EDITION_1.resolve("answer-key.csv")).stream().skip(1).toList();
        List<String> manifest2 = MANIFEST.stream().map(c -> String.join(",", c)).toList();
        List<String> key2 = KEY.stream().map(c -> String.join(",", c)).toList();

        assertThat(manifest1).hasSize(25);
        for (String line : manifest1) {
            String file = line.substring(0, line.indexOf(','));
            assertThat(SampleEdition2.directory().resolve(file)).as(file).hasSameBinaryContentAs(EDITION_1.resolve(file));
        }
        assertThat(manifest2).containsAll(manifest1);
        // From 2026-04-01 on, the key is edition 1's key and nothing else, each account's rows in edition 1's order.
        List<String> window = key2.stream().filter(line -> !LocalDate.parse(line.split(",")[2]).isBefore(WINDOW))
                .toList();
        assertThat(window).containsExactlyInAnyOrderElementsOf(key1);
        for (String account : List.of("northfield-checking", "northfield-savings", "apex-visa", "summit-card")) {
            assertThat(window.stream().filter(line -> line.split(",")[1].equals(account)).toList()).as(account)
                    .containsExactlyElementsOf(key1.stream().filter(line -> line.split(",")[1].equals(account)).toList());
        }
        // Edition 1's own opening balances are where the generated months end.
        for (String line : manifest1) {
            String[] cells = line.split(",");
            if (cells[0].endsWith("_2026-04.csv")) {
                String before = MANIFEST.stream().filter(c -> c[1].equals(cells[1])
                        && LocalDate.parse(c[3]).plusDays(1).equals(LocalDate.parse(cells[2]))).findFirst()
                        .orElseThrow()[5];
                assertThat(before).as(cells[1]).isEqualTo(cells[4]);
            }
        }
    }

    @Test
    void theYearsBeforeLeaveEdition1sAllDataQuestionsAsTheyWere() {
        List<String[]> before = KEY.stream().filter(c -> LocalDate.parse(c[2]).isBefore(WINDOW)).toList();

        assertThat(before).hasSize(KEY.size() - 267);
        for (String word : RESERVED) {
            assertThat(before).as("no generated row names %s", word).noneMatch(c -> c[3].toUpperCase().contains(word));
        }
        // Edition 1 owns the one duplicate charge: no generated row repeats another.
        Set<String> seen = new HashSet<>();
        assertThat(before).allSatisfy(c -> assertThat(seen.add(c[1] + "|" + c[2] + "|" + c[3] + "|" + c[4]))
                .as("%s %s %s", c[1], c[2], c[3]).isTrue());
        assertThat(before).as("no account edition 1's questions ask about and don't find").noneMatch(
                c -> c[3].toUpperCase().contains("HORIZON"));
    }

    @Test
    void theStoryTheMultiYearQuestionsAskAbout() {
        // Rent until May 2019, a mortgage from June 2019 until the move, then edition 1's rent.
        assertThat(months("ELMHURST COMMONS APTS RENT")).first().isEqualTo(YearMonth.of(2016, 10));
        assertThat(months("ELMHURST COMMONS APTS RENT")).last().isEqualTo(YearMonth.of(2019, 5));
        assertThat(months("CEDAR RIDGE MORTGAGE PMT")).hasSize(82).first().isEqualTo(YearMonth.of(2019, 6));
        assertThat(months("CEDAR RIDGE MORTGAGE PMT")).last().isEqualTo(YearMonth.of(2026, 3));
        assertThat(months("PARKSIDE PROPERTY MGMT RENT")).first().isEqualTo(YearMonth.of(2026, 4));
        assertThat(category("CEDAR RIDGE MORTGAGE PMT")).containsOnly("Mortgage");
        assertThat(category("ELMHURST COMMONS APTS RENT")).containsOnly("Housing");
        // A car loan of 60 payments that ends.
        assertThat(months("LAKESHORE AUTO FINANCE LOAN PMT")).hasSize(60).last().isEqualTo(YearMonth.of(2022, 2));
        // A job change: one employer until August 2021, the other from September.
        assertThat(months("HALVORSEN FREIGHT PAYROLL")).last().isEqualTo(YearMonth.of(2021, 8));
        assertThat(months("BRIGHTWAY LOGISTICS PAYROLL")).first().isEqualTo(YearMonth.of(2021, 9));
        // One fraud charge, reversed in full.
        List<String[]> fraud = KEY.stream().filter(c -> c[7].startsWith("fraud")).toList();
        assertThat(fraud).hasSize(2);
        assertThat(new BigDecimal(fraud.get(0)[4]).add(new BigDecimal(fraud.get(1)[4]))).isEqualByComparingTo("0");
        // Prices creep, and a few purchases come back.
        assertThat(KEY.stream().filter(c -> c[7].equals("price_increase")).count()).isGreaterThan(20);
        assertThat(KEY.stream().filter(c -> c[7].equals("refund")).count()).isBetween(5L, 30L);
        assertThat(amounts("NETFLIX.COM")).containsExactly("-9.99", "-10.99", "-12.99", "-13.99", "-15.49");
        // Seasons: December's shopping is well above the usual month's.
        BigDecimal december = spent("Shopping", 12);
        BigDecimal june = spent("Shopping", 6);
        assertThat(december).isGreaterThan(june.multiply(new BigDecimal("1.4")));
    }

    private static List<YearMonth> months(String words) {
        return KEY.stream().filter(c -> c[3].startsWith(words)).map(c -> YearMonth.from(LocalDate.parse(c[2])))
                .distinct().sorted().toList();
    }

    private static Set<String> category(String words) {
        return KEY.stream().filter(c -> c[3].startsWith(words)).map(c -> c[5]).collect(Collectors.toSet());
    }

    private static List<String> amounts(String description) {
        return KEY.stream().filter(c -> c[3].equals(description)).map(c -> c[4]).distinct().toList();
    }

    private static BigDecimal spent(String category, int month) {
        return KEY.stream().filter(c -> c[5].equals(category) && LocalDate.parse(c[2]).getMonthValue() == month
                        && LocalDate.parse(c[2]).isBefore(WINDOW))
                .map(c -> new BigDecimal(c[4]).negate()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
