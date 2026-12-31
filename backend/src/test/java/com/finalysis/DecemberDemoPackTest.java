package com.finalysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.support.DecemberDemoPack;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.SampleEdition2;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * The December 2026 demo pack (docs/plans/phase-10.md §27), as {@code scripts/gen-demo-pack.py} writes it: the same
 * seed gives the same bytes, the result is the lock's, the committed answer key is the one the generator computes,
 * every balance carries on from edition 2 through the catch-up into December, and the December files hold every
 * scenario the brief lists. Since step 10-25 (§31) the December files run to the 31st: the pack as it was to the 22nd
 * is in it row for row, and every account's files cover every day of the month. No database:
 * {@code DecemberDemoImportTest} imports it.
 */
class DecemberDemoPackTest {

    /** file, account, date, description, amount, category, is_transfer, tags, rules */
    private static final List<String[]> KEY = DecemberDemoPack.answerKey();
    private static final List<String[]> DECEMBER = DecemberDemoPack.december();
    private static final List<String[]> CATCH_UP = DecemberDemoPack.catchUp();

    /**
     * The pack of step 10-21, which ended on 2026-12-22: its 192 rows (account, date, description and amount, sorted,
     * one a line) and its catch-up folder (each file's path and SHA-256, in path order), each as a SHA-256 taken from
     * that pack before step 10-25 changed the generator. The generator holds the same two values.
     */
    private static final String FIRST_PACK_ROWS = "384c2e66ec823602847c04737e4a0b2900109f10f1c7170f5d20e5f36a7fee69";
    private static final String FIRST_PACK_CATCH_UP = "d6d90b7a03d31497cf926f62a12710b48dd364d95637c1a0c0148d396fe0ee97";
    private static final String ADDED_ON_THE_FIRST = "first_day_coverage";

    @Test
    void theSameSeedGivesTheSameBytesAndAnotherSeedDoesNot(@TempDir Path temp) {
        Map<String, String> lock = DecemberDemoPack.lock();

        // Without --no-check the generator also holds the committed answer key to the one it computes.
        assertThat(DecemberDemoPack.run(temp.resolve("again"))).contains("SHA-256 " + lock.get("sha256"))
                .contains("Matches the lock.");
        assertThat(DecemberDemoPack.run(temp.resolve("other"), "--seed", "7", "--no-check")).contains("SHA-256 ")
                .doesNotContain(lock.get("sha256"));
        assertThat(KEY).hasSize(Integer.parseInt(lock.get("transactions")));
    }

    /** Two runs into two folders: every file the generator writes is the same, byte for byte. */
    @Test
    void twoRunsWriteTheSameFilesByteForByte(@TempDir Path temp) throws IOException {
        DecemberDemoPack.run(temp.resolve("one"), "--no-check");
        DecemberDemoPack.run(temp.resolve("two"), "--no-check");

        List<Path> files;
        try (Stream<Path> walk = Files.walk(temp.resolve("one"))) {
            files = walk.filter(Files::isRegularFile).map(temp.resolve("one")::relativize).sorted().toList();
        }
        assertThat(files).hasSizeGreaterThan(20);
        for (Path file : files) {
            assertThat(temp.resolve("two").resolve(file)).as(file.toString())
                    .hasSameBinaryContentAs(temp.resolve("one").resolve(file));
        }
    }

    /**
     * Step 10-25 added to the pack and changed nothing in it: the rows dated up to 2026-12-22 are the first pack's,
     * but for the one added on the 1st, and the catch-up files are the first pack's bytes.
     */
    @Test
    void theRowsToThe22ndAndTheCatchUpAreTheFirstPacks() throws IOException {
        List<String[]> toThe22nd = KEY.stream().filter(c -> c[2].compareTo("2026-12-22") <= 0).toList();
        List<String[]> added = toThe22nd.stream().filter(c -> c[7].contains(ADDED_ON_THE_FIRST)).toList();
        assertThat(added).as("one row was added before the 23rd: savings had none on the 1st").singleElement()
                .satisfies(c -> assertThat(c).startsWith("december/Northfield Savings - Transaction History.csv",
                        "northfield-savings", "2026-12-01", "INTEREST PAID PRIOR PERIOD ADJUSTMENT", "0.37"));
        List<String> kept = toThe22nd.stream().filter(c -> !c[7].contains(ADDED_ON_THE_FIRST))
                .map(c -> String.join(",", c[1], c[2], c[3], c[4])).sorted().toList();
        assertThat(kept).hasSize(192);
        assertThat(sha256(String.join("\n", kept) + "\n")).as("account, date, description and amount of every row "
                + "dated up to 2026-12-22").isEqualTo(FIRST_PACK_ROWS);

        Path pack = DecemberDemoPack.directory();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(pack.resolve("catch-up"))) {
            files = walk.filter(Files::isRegularFile).toList();
        }
        StringBuilder listing = new StringBuilder();
        for (String name : files.stream().map(f -> pack.relativize(f).toString().replace('\\', '/')).sorted().toList()) {
            listing.append(name).append(' ').append(sha256(Files.readAllBytes(pack.resolve(name)))).append('\n');
        }
        assertThat(sha256(listing.toString())).as("the catch-up files, byte for byte").isEqualTo(FIRST_PACK_CATCH_UP);
        // Everything else is after the 22nd.
        assertThat(KEY.size() - toThe22nd.size()).isEqualTo(DecemberDemoPack.expected().get("lastWeek").intValue())
                .isGreaterThanOrEqualTo(20);
    }

    /**
     * The app's rule for a complete month ({@code CoverageMap}): every account expected in it has statements covering
     * every one of its days, a statement covers its period, and the Import tab reads a CSV file's period from its
     * first and last printed date. So each account's December files, in order, leave no day of December out and
     * share none. {@code DecemberDemoImportTest} asks the app itself.
     */
    @Test
    void everyAccountsFilesCoverEveryDayOfDecemberOnce() {
        for (String account : DECEMBER.stream().map(c -> c[1]).distinct().toList()) {
            List<String[]> files = DECEMBER.stream().filter(c -> c[1].equals(account)).toList();
            LocalDate next = null;
            for (String[] file : files) {
                LocalDate start = LocalDate.parse(file[3]);
                if (next == null) {
                    assertThat(start).as("%s begins on or before the 1st", file[0])
                            .isBeforeOrEqualTo(LocalDate.of(2026, 12, 1));
                } else {
                    assertThat(start).as("%s begins the day after the file before it ends", file[0]).isEqualTo(next);
                }
                next = LocalDate.parse(file[4]).plusDays(1);
            }
            assertThat(next).as("%s ends on the 31st", account).isEqualTo(LocalDate.of(2027, 1, 1));
        }
        JsonNode expected = DecemberDemoPack.expected();
        assertThat(expected.get("decemberCoverage").stringValue()).isEqualTo("COMPLETE");
        assertThat(expected.get("latestCompleteMonth").stringValue()).isEqualTo("2026-12");
    }

    private static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The pack is built on edition 2 as locked: its lock names edition 2's checksum, and the generator checks it. */
    @Test
    void edition2IsTheOneItsLockNames() {
        assertThat(DecemberDemoPack.lock().get("edition2")).isEqualTo(SampleEdition2.lock().get("sha256"));
    }

    @Test
    void theCommittedAnswerKeyIsTheGeneratorsAndCarriesItsHeadlineFigures(@TempDir Path temp) throws IOException {
        Path written = temp.resolve("key.md");
        DecemberDemoPack.run(temp.resolve("pack"), "--key-out", written.toString());
        String key = Files.readString(DecemberDemoPack.ANSWER_KEY);

        assertThat(key).isEqualTo(Files.readString(written));
        JsonNode answers = DecemberDemoPack.expected().get("answers");
        for (String figure : List.of("spentThisMonth", "groceriesThisMonth", "groceriesLastMonth", "charityThisYear",
                "dining2026", "groceriesAllTime", "netflixNow")) {
            assertThat(key).as(figure).contains(grouped(answers.get(figure).stringValue()));
        }
        assertThat(key).contains("Today is 2026-12-31.").contains("is a complete month in the app")
                .contains("| Category | November | December | October to December |")
                .contains("holds 1 transaction and a total of " + grouped(DecemberDemoPack.expected().get("taxExport")
                        .get("total").stringValue()) + ".");
        for (String question : List.of("How much did I spend this month?",
                "What did I spend on groceries this month compared with last month?", "Which subscription went up?",
                "Were there any duplicate charges this month?", "What was my biggest purchase in December?",
                "How much did I give to charity this year?", "How much has my Netflix price gone up since 2017?",
                "How much did I spend on dining in 2026?",
                "How much have I spent on groceries since my data starts?")) {
            assertThat(key).contains("| " + question + " | `");
        }
    }

    /** 1234.50 as the key prints it: 1,234.50. */
    private static String grouped(String amount) {
        return String.format("%,.2f", new BigDecimal(amount));
    }

    @Test
    void everyBalanceCarriesFromEdition2ThroughTheCatchUpIntoDecember() throws IOException {
        Map<String, List<String[]>> keyByFile = KEY.stream().collect(Collectors.groupingBy(c -> c[0]));
        for (String account : List.of("northfield-checking", "northfield-savings", "apex-visa", "summit-card")) {
            String[] last = SampleEdition2.manifest().stream().filter(c -> c[1].equals(account))
                    .reduce((a, b) -> b).orElseThrow();
            BigDecimal balance = new BigDecimal(last[5]);
            LocalDate next = LocalDate.parse(last[3]).plusDays(1);
            List<String[]> statements = new ArrayList<>();
            CATCH_UP.stream().filter(c -> c[1].equals(account))
                    .forEach(c -> statements.add(new String[] {"catch-up/" + c[0], c[2], c[3], c[4], c[5]}));
            DECEMBER.stream().filter(c -> c[1].equals(account))
                    .forEach(c -> statements.add(new String[] {"december/" + c[0], c[3], c[4], c[5], c[6]}));
            assertThat(statements).as(account).hasSizeGreaterThanOrEqualTo(2);
            for (String[] statement : statements) {
                assertThat(new BigDecimal(statement[3])).as("%s opens where the one before closed", statement[0])
                        .isEqualByComparingTo(balance);
                if (statement[0].startsWith("catch-up/")) {
                    assertThat(LocalDate.parse(statement[1])).as("%s leaves no day out", statement[0]).isEqualTo(next);
                } else {
                    assertThat(LocalDate.parse(statement[1])).as(statement[0]).isBetween(next, next.plusDays(1));
                }
                BigDecimal moved = keyByFile.get(statement[0]).stream().map(c -> new BigDecimal(c[4]))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                balance = balance.add(moved);
                assertThat(new BigDecimal(statement[4])).as("%s: opening plus its rows", statement[0])
                        .isEqualByComparingTo(balance);
                printedBalances(statement[0], new BigDecimal(statement[3]), balance);
                next = LocalDate.parse(statement[2]).plusDays(1);
            }
        }
        String[] opened = DECEMBER.getLast();
        assertThat(opened[1]).isEqualTo(DecemberDemoPack.newAccount()[0]);
        assertThat(opened[5]).as("a new card opens owing nothing").isEqualTo("0.00");
        assertThat(opened[3]).as("its file is asked for the whole month").isEqualTo("2026-12-01");
        assertThat(KEY.stream().filter(c -> c[1].equals(opened[1])).map(c -> c[2]).min(String::compareTo))
                .as("its first purchase").hasValue("2026-12-03");
    }

    /** A bank account prints a running balance: every row's is the one before plus the row, never below zero. */
    private static void printedBalances(String file, BigDecimal opening, BigDecimal closing) throws IOException {
        List<String> lines = Files.readAllLines(DecemberDemoPack.directory().resolve(file));
        if (!lines.getFirst().equals("Date,Description,Debit,Credit,Balance")) {
            return;
        }
        BigDecimal balance = opening;
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",", -1);
            balance = balance.add(cells[2].isEmpty() ? new BigDecimal(cells[3]) : new BigDecimal(cells[2]).negate());
            assertThat(new BigDecimal(cells[4])).as("%s: %s", file, line).isEqualByComparingTo(balance);
            assertThat(balance.signum()).as("%s is never overdrawn: %s", file, line).isNotNegative();
        }
        assertThat(balance).isEqualByComparingTo(closing);
    }

    @Test
    void sixDecemberFilesForFiveAccountsInTwoFormatsEndingOnThe31st() throws IOException {
        assertThat(DECEMBER).extracting(c -> c[1]).containsExactly("northfield-checking", "northfield-savings",
                "apex-visa", "apex-visa", "summit-card", "meridian-store-card");
        assertThat(DECEMBER).extracting(c -> c[2]).containsOnly("CSV", "QFX (OFX 2)").contains("QFX (OFX 2)");
        assertThat(DECEMBER).allSatisfy(c -> {
            assertThat(DecemberDemoPack.directory().resolve("december").resolve(c[0])).isRegularFile();
            assertThat(LocalDate.parse(c[4])).as(c[0]).isBeforeOrEqualTo(LocalDate.of(2026, 12, 31));
        });
        assertThat(DECEMBER).extracting(c -> c[4]).as("the Apex statement closes on the 14th; its activity and "
                + "every other account run to the 31st").contains("2026-12-14").filteredOn(
                        end -> end.equals("2026-12-31")).hasSize(5);
        // A name that carries an end date carries the real one; the Apex pair is a statement and what came after.
        assertThat(DECEMBER).extracting(c -> c[0]).containsExactly("Northfield-Checking-x1001-2026-12-31.csv",
                "Northfield Savings - Transaction History.csv", "Apex_Statement_Closing_2026-12-14.csv",
                "Apex_RecentActivity_2026-12-31.csv", "summit-card-3001-activity-2026-12.csv",
                "Meridian-Card-Activity.qfx");
        assertThat(DECEMBER.get(2)[3] + " " + DECEMBER.get(2)[4]).isEqualTo("2026-11-15 2026-12-14");
        assertThat(DECEMBER.get(3)[3] + " " + DECEMBER.get(3)[4]).isEqualTo("2026-12-15 2026-12-31");
        // Bank-export names: two carry their account's last four digits, and the savings file carries none.
        assertThat(DECEMBER.getFirst()[0]).contains("1001");
        assertThat(DECEMBER.get(4)[0]).contains("3001");
        assertThat(DECEMBER.get(1)[0]).doesNotContainPattern("[0-9]");
        // No file of an account the vault already has states its account: only the new card's QFX does.
        String qfx = Files.readString(DecemberDemoPack.directory().resolve("december").resolve(DECEMBER.getLast()[0]));
        assertThat(qfx).contains("<CCACCTFROM><ACCTID>").contains(DecemberDemoPack.newAccount()[4] + "</ACCTID>")
                .contains("<DTSTART>20261201</DTSTART>").contains("<DTEND>20261231</DTEND>");
        assertThat(CATCH_UP).hasSize(7).allSatisfy(c -> assertThat(c[0]).endsWith(".csv"));
    }

    @Test
    void theDecemberFilesHoldEveryScenarioOfTheBrief() {
        List<String[]> december = KEY.stream().filter(c -> c[0].startsWith("december/")).toList();
        Map<String, Long> tags = december.stream().flatMap(c -> List.of(c[7].split(" ")).stream())
                .filter(tag -> !tag.isEmpty()).collect(Collectors.groupingBy(tag -> tag, Collectors.counting()));

        assertThat(tags).containsEntry("paycheck", 3L).containsEntry("bonus", 1L).containsEntry("price_increase", 1L)
                .containsEntry("new_subscription", 1L).containsEntry("new_recurring", 1L)
                .containsEntry("duplicate", 2L).containsEntry("large_purchase", 1L).containsEntry("refund", 1L)
                .containsEntry("reversed", 1L).containsEntry("reversal", 1L).containsEntry("atm", 1L)
                .containsEntry("bank_fee", 1L).containsEntry("savings_interest", 2L)
                .containsEntry("month_end_interest", 1L).containsEntry("holiday_return", 1L)
                .containsEntry("card_payment", 4L).containsEntry(ADDED_ON_THE_FIRST, 1L)
                .containsEntry("person_to_person", 1L).containsEntry("donation", 1L).containsEntry("medical_bill", 1L)
                .containsEntry("pharmacy", 1L).containsEntry("vehicle_registration", 1L)
                .containsEntry("food_delivery", 1L).containsEntry("vague", 2L).containsEntry("foreign_currency", 1L)
                .containsEntry("foreign_currency_fee", 1L).containsEntry("first_purchase", 1L)
                .containsEntry("opening_credit", 1L).containsEntry("tax_mark_demo", 4L);
        assertThat(tags.get("rideshare")).isGreaterThanOrEqualTo(2);
        assertThat(tags.get("holiday_shopping")).isGreaterThanOrEqualTo(8);
        // Both sides of each transfer are in the December files, in two files.
        assertThat(december.stream().filter(c -> c[6].equals("true"))).hasSize(8);
        // The last week of the year: a refund on a card, the month's interest and a paycheck on the 31st, a card
        // payment on each side, and no merchant the rules or the key did not already have.
        List<String[]> lastWeek = december.stream().filter(c -> c[2].compareTo("2026-12-22") > 0).toList();
        assertThat(lastWeek).anyMatch(c -> c[7].contains("holiday_return") && c[5].equals("Refunds & Rebates")
                        && c[1].equals("apex-visa") && new BigDecimal(c[4]).signum() > 0)
                .anyMatch(c -> c[7].contains("month_end_interest") && c[2].equals("2026-12-31"))
                .anyMatch(c -> c[7].contains("paycheck") && c[2].equals("2026-12-31"))
                .allMatch(c -> !c[5].isEmpty());
        assertThat(lastWeek.stream().filter(c -> c[7].contains("card_payment") && c[6].equals("true"))).hasSize(2);
        Set<String> before = december.stream().filter(c -> c[2].compareTo("2026-12-22") <= 0)
                .map(c -> c[3].replaceAll("\\*[A-Z0-9]{6,}$", "*")).collect(Collectors.toSet());
        assertThat(lastWeek.stream().filter(c -> c[8].equals("no")).map(c -> c[3])).as("left for Corgi in the last "
                + "week: only merchants of the weeks before").allMatch(before::contains);
        assertThat(december.stream().filter(c -> c[3].contains("DONATION") || c[7].contains("donation")))
                .as("the one donation").singleElement().satisfies(c -> assertThat(c[4]).isEqualTo("-150.00"));
        assertThat(december.stream().filter(c -> c[7].contains("large_purchase") || new BigDecimal(c[4])
                .compareTo(new BigDecimal("-500")) <= 0 && !c[6].equals("true") && !c[3].contains("RENT")))
                .as("one large purchase").singleElement().satisfies(c -> assertThat(c[4]).isEqualTo("-2149.99"));
        // The duplicate: the same account, description, amount and day.
        List<String[]> duplicate = december.stream().filter(c -> c[7].contains("duplicate")).toList();
        assertThat(duplicate.get(0)).containsExactly(duplicate.get(1));
        // The rest of the list, by merchant, among the rows dated in December.
        Set<String> names = december.stream().filter(c -> c[2].startsWith("2026-12")).map(c -> c[3])
                .collect(Collectors.toSet());
        assertThat(names).anyMatch(n -> n.contains("RENT")).anyMatch(n -> n.contains("WIRELESS"))
                .anyMatch(n -> n.contains("POWER CO")).anyMatch(n -> n.contains("WATER UTIL"))
                .anyMatch(n -> n.contains("NETFLIX")).anyMatch(n -> n.contains("Google One"))
                .noneMatch(n -> n.contains("SPOTIFY")).anyMatch(n -> n.contains("SHELL OIL"))
                .anyMatch(n -> n.contains("SAFEWAY")).anyMatch(n -> n.contains("TRADER JOE"))
                .anyMatch(n -> n.contains("GIANT FOOD")).anyMatch(n -> n.contains("UBER"))
                .anyMatch(n -> n.contains("LYFT"));
        assertThat(names.stream().filter(n -> List.of("BLUE BEAN CAFE", "CHIPOTLE", "DOORDASH", "NAKAMURA RAMEN",
                "OLIVE & EMBER").stream().anyMatch(n::contains)).map(n -> n.replaceAll("[0-9 ]+$", "")).distinct())
                .as("dining at five places").hasSize(5);
        assertThat(names.stream().filter(n -> n.matches(".*#?[0-9]{2,} [A-Z ]+ VA$"))).as("a store number and a city")
                .hasSizeGreaterThanOrEqualTo(5);
        // At least eight merchants the rules do not know, two of them vague.
        JsonNode expected = DecemberDemoPack.expected();
        assertThat(expected.get("leftForCorgi").size() + expected.get("leftForReview").size())
                .isGreaterThanOrEqualTo(8);
        assertThat(expected.get("leftForReview").size()).isEqualTo(3);
    }

    @Test
    void threeReceiptsEachMatchADecemberTransactionAndAddUp() {
        List<DecemberDemoPack.Receipt> receipts = DecemberDemoPack.receipts();

        assertThat(receipts).extracting(DecemberDemoPack.Receipt::format).containsExactly("jpg", "jpg", "png");
        assertThat(receipts).filteredOn(r -> r.turnedDegrees() != 0).hasSize(1);
        for (DecemberDemoPack.Receipt receipt : receipts) {
            assertThat(KEY).as(receipt.name()).anyMatch(c -> c[0].startsWith("december/") && c[1].equals(
                    receipt.account()) && c[2].equals(receipt.date()) && c[3].equals(receipt.description())
                    && c[4].equals(receipt.amount()));
            String total = receipt.amount().substring(1);
            assertThat(receipt.lines()).as(receipt.name()).anyMatch(line -> line.matches("TOTAL +" + total));
        }
        assertThat(receipts.get(0).lines()).contains("MODEL PX-55Q8A");
        // The grocery receipt: eight or more items, and they add up to its total.
        List<String> items = receipts.get(1).lines().stream().filter(line -> line.matches(".* [0-9]+\\.[0-9]{2}")
                && !line.startsWith("TOTAL")).toList();
        assertThat(items).hasSizeGreaterThanOrEqualTo(8);
        assertThat(items.stream().map(line -> new BigDecimal(line.substring(line.lastIndexOf(' ') + 1)))
                .reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(receipts.get(1).amount().substring(1));
    }

    /** Edition 1 is what it was: the pack is generated beside it, never into it. */
    @Test
    void edition1sFilesAreNotThePacks() throws IOException {
        List<String> edition1 = Files.readAllLines(ImportTestSupport.SAMPLE_DATA.resolve("statements-manifest.csv"));
        assertThat(edition1).hasSize(27);
        assertThat(CATCH_UP).noneMatch(c -> edition1.stream().anyMatch(line -> line.startsWith(c[0] + ",")));
    }
}
