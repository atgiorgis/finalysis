package com.finalysis.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.finalysis.analytics.ReceiptSearchProperties;
import com.finalysis.categorize.CategorizeRows;
import com.finalysis.categorize.MerchantCleaner;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.ReceiptTextFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receipt search (docs/plans/phase-10.md §26; ACC-03): the two floors against the plan's table of pairs; the app's
 * search on {@code GET /api/transactions} (ranked, with the matching line, together with the other filters); and
 * the stricter filter of {@code GET /api/analytics/transactions}, which a chat tool and a citation read, and which
 * returns no line. Receipt text is written by SQL ({@link ReceiptTextFixture}): nothing here reads an image.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class ReceiptSearchTest {

    private final MockMvc mvc;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;
    private final ReceiptSearchProperties floors;
    private final CategorizeRows rows;

    ReceiptSearchTest(MockMvc mvc, JsonMapper json, JdbcTemplate jdbc, MerchantCleaner cleaner,
                      ReceiptSearchProperties floors) {
        this.mvc = mvc;
        this.json = json;
        this.jdbc = jdbc;
        this.floors = floors;
        this.rows = new CategorizeRows(jdbc, cleaner);
    }

    private long appliance;
    private long grocery;
    private long office;
    private long soap;
    private long bare;

    @BeforeEach
    void fiveTransactionsFourWithReceipts() {
        rows.account("Receipt Search Card", "CREDIT_CARD", "7411");
        appliance = rows.txn("QUORVEX APPLIANCES 12", "-689.00", "2025-03-14");
        grocery = rows.txn("MARLOWE GROCER 7", "-25.74", "2025-06-02");
        office = rows.txn("PELLHAM OFFICE SUPPLY", "-12.10", "2026-01-09");
        soap = rows.txn("MARLOWE GROCER 7", "-9.48", "2026-02-11");
        bare = rows.txn("TINDERBOX CAFE", "-4.50", "2026-02-12");
        ReceiptTextFixture.attach(jdbc, appliance, List.of("QUORVEX APPLIANCES", "BOSCH DISHWASHER 24IN SS 649.00",
                "INSTALL KIT 40.00", "TOTAL 689.00"));
        ReceiptTextFixture.attach(jdbc, grocery, List.of("MARLOWE GROCER", "OAT MILK 1L 4.29", "A BATTERIES 8PK 12.99",
                "SOURDOUGH LOAF 6.50"));
        ReceiptTextFixture.attach(jdbc, office, List.of("PELLHAM OFFICE", "COPY PAPER A4 500", "AA BATTERIES 4PK"));
        ReceiptTextFixture.attach(jdbc, soap, List.of("MARLOWE GROCER", "DISH SOAP 2.99", "OAT MILK 1L 4.29"));
    }

    private JsonNode read(String path, String... params) throws Exception {
        var request = get(path);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return json.readTree(response.getContentAsString());
    }

    private int status(String path, String... params) throws Exception {
        var request = get(path);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asLong()));
        return ids;
    }

    private static String line(JsonNode page, long id) {
        for (JsonNode item : page.get("items")) {
            if (item.get("id").asLong() == id) {
                return item.has("receiptLine") ? item.get("receiptLine").asString() : null;
            }
        }
        throw new AssertionError("txn " + id + " is not listed");
    }

    // ------------------------------------------------------------------ the floors

    /** A search, a receipt line, and where the pair should fall. */
    private record Pair(String search, String line, boolean app, boolean tool, String why) {
    }

    /**
     * The plan's table (§26.4), through {@code receipt_matches()} at both floors. {@code app} and {@code tool} are
     * what the floors do, not always what one would wish: the last two groups are the pairs neither floor
     * separates, kept here so that a changed floor, or a changed pg_trgm, shows.
     */
    private static final List<Pair> PAIRS = List.of(
            // whole words: both, whatever the floor
            new Pair("oat milk", "OAT MILK 1L", true, true, "whole words"),
            new Pair("milk oat", "OAT MILK 1L", true, true, "whole words in another order"),
            new Pair("batteries", "A BATTERIES 8PK", true, true, "a whole word beside a misread one"),
            new Pair("copay", "RX 0000000 COPAY", true, true, "whole word"),
            // close spellings: both
            new Pair("aa batteries", "A BATTERIES 8PK", true, true, "the receipt misread AA as A"),
            new Pair("a batteries", "AA BATTERIES 8PK", true, true, "the search has the misreading"),
            new Pair("battery", "AA BATTERIES 8PK", true, true, "singular for plural"),
            new Pair("dishwsr", "BOSCH DISHWASHER 24IN SS", true, true, "an abbreviation typed"),
            new Pair("dishwashr", "BOSCH DISHWASHER 24IN SS", true, true, "a letter dropped"),
            new Pair("dishwasher", "BOSCH DISHWASHR 24IN SS", true, true, "a letter dropped on the receipt"),
            new Pair("sourdogh", "SOURDOUGH LOAF", true, true, "a typing slip"),
            new Pair("sourdough", "S0URDOUGH LOAF", true, true, "O read as zero"),
            new Pair("instal", "INSTALL KIT", true, true, "a prefix"),
            new Pair("cornr markt", "CORNER MARKET 0412", true, true, "each word close"),
            // weaker: the app shows them, ranked low; a tool does not get them
            new Pair("dishwasher", "BOSCH DISHWSHR 24IN SS", true, false, "a heavy abbreviation on the receipt"),
            new Pair("vitamn d", "VITAMIN D3", true, false, "a slip, and a word too short to match by itself"),
            new Pair("dishwsr", "DISH SOAP", true, false, "wrong, and the app shows it below the right one"),
            new Pair("oat", "COAT HANGER", true, false, "wrong: a word inside another"),
            new Pair("battery", "BUTTERY ROLLS", true, false, "wrong: one letter apart"),
            new Pair("vitamin", "VITA COCO", true, false, "wrong: a shared start"),
            new Pair("copay", "COPY PAPER", true, false, "wrong: one letter apart"),
            new Pair("dishwasher", "WASHER FLUID", true, false, "wrong: a shared end"),
            // misses: neither
            new Pair("milk", "SILK SCARF", false, false, "one letter apart, too short to be close"),
            new Pair("sourdough", "SOUR CREAM", false, false, "a shared start"),
            new Pair("dishwasher", "DISH SOAP", false, false, "a shared start"),
            new Pair("batteries", "BAT 4.99", false, false, "a shared start"),
            new Pair("loaf", "LEAF TEA", false, false, "one letter apart"),
            new Pair("dishwasher", "SOURDOUGH LOAF", false, false, "nothing shared"),
            // NOT SEPARATED by either floor: wrong, and above both
            new Pair("oat", "OATMEAL 500G", true, true, "NOT SEPARATED: a prefix of another word"),
            new Pair("kit", "KITKAT", true, true, "NOT SEPARATED: a prefix of another word"),
            new Pair("market", "MARKER PEN", true, true, "NOT SEPARATED: one letter apart in a long word"),
            new Pair("install", "INSTANT NOODLES", true, true, "NOT SEPARATED: a long shared start"),
            // NOT SEPARATED by either floor: right, and below both
            new Pair("total", "T0TAL 25.74", false, false, "NOT SEPARATED: a misread letter in a short word"));

    @Test
    void theTwoFloorsAgainstTheTableOfPairs() {
        assertThat(floors.appFloor()).isEqualByComparingTo("0.45");
        assertThat(floors.toolFloor()).isEqualByComparingTo("0.60");
        long txn = rows.txn("FLOORS TABLE", "-1.00", "2026-03-03");
        List<String> wrong = new ArrayList<>();
        for (Pair pair : PAIRS) {
            long receipt = ReceiptTextFixture.attach(jdbc, txn, List.of(pair.line()));
            String words = String.join(" ", com.finalysis.analytics.ReceiptFilter.wordsOf(pair.search()));
            boolean app = matches(receipt, words, floors.appFloor());
            boolean tool = matches(receipt, words, floors.toolFloor());
            Double similarity = jdbc.queryForObject("SELECT word_similarity(?, ?)::float8", Double.class, words,
                    pair.line());
            System.out.printf("ReceiptSearchTest pair: %-14s | %-26s | app %-3s | tool %-3s | %.2f | %s%n",
                    pair.search(), pair.line(), app ? "yes" : "no", tool ? "yes" : "no", similarity, pair.why());
            if (app != pair.app() || tool != pair.tool()) {
                wrong.add(pair.search() + " / " + pair.line() + ": app " + app + ", tool " + tool);
            }
        }
        assertThat(wrong).as("pairs that fall elsewhere than the plan's table says").isEmpty();
        assertThat(PAIRS.stream().filter(p -> p.tool() && !p.app())).as("a tool match is always an app match")
                .isEmpty();
    }

    private boolean matches(long receipt, String words, java.math.BigDecimal floor) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT receipt_matches(?, string_to_array(?, ' '), ?, ?::real)", Boolean.class, receipt, words,
                words, floor));
    }

    @Test
    void aSearchWithoutALetterOrADigitMatchesNothingAndAWordListIsTakenLiterally() {
        long receipt = ReceiptTextFixture.attach(jdbc, bare, List.of("OAT MILK 1L", "100% JUICE", "A & B'S (x)"));

        assertThat(jdbc.queryForObject("SELECT receipt_matches(?, ARRAY[]::text[], '', 0.45)", Boolean.class,
                receipt)).isFalse();
        // what the tokenizer leaves of anything typed: lower-case letters and digits, nothing a query could act on
        assertThat(com.finalysis.analytics.ReceiptFilter.wordsOf("OAT'; DROP TABLE txn; -- & | ! (milk):*"))
                .containsExactly("oat", "drop", "table", "txn", "milk");
        assertThat(com.finalysis.analytics.ReceiptFilter.wordsOf("  %_* ' \" ")).isEmpty();
        assertThat(com.finalysis.analytics.ReceiptFilter.wordsOf("a b c d e f g h i j")).hasSize(8);
        assertThat(matches(receipt, "juice 100", floors.appFloor())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).isGreaterThanOrEqualTo(5);
    }

    // ------------------------------------------------------------------ A. the app's search

    @Test
    void theAppRanksWholeWordsFirstThenCloserSpellingsAndShowsTheLineThatMatched() throws Exception {
        JsonNode found = read("/api/transactions", "receiptWords", "dishwsr");

        assertThat(ids(found)).as("the dishwasher's receipt, then the weaker DISH SOAP one").containsExactly(appliance,
                soap);
        assertThat(line(found, appliance)).isEqualTo("BOSCH DISHWASHER 24IN SS 649.00");
        assertThat(line(found, soap)).isEqualTo("DISH SOAP 2.99");
        assertThat(found.get("total").asLong()).isEqualTo(2);
        JsonNode first = found.get("items").get(0);
        assertThat(first.get("txnDate").asString()).isEqualTo("2025-03-14");
        assertThat(first.get("amount").asString()).isEqualTo("-689.00");
        assertThat(first.get("accountName").asString()).isEqualTo("Receipt Search Card");
        assertThat(first.get("merchant").asString()).isNotBlank();
        assertThat(first.get("receiptCount").asInt()).isEqualTo(1);

        // whole words before a close spelling, whatever the dates: the older grocery receipt has the word itself
        JsonNode batteries = read("/api/transactions", "receiptWords", "A BATTERIES");
        assertThat(ids(batteries)).containsExactly(grocery, office);
        assertThat(line(batteries, grocery)).isEqualTo("A BATTERIES 8PK 12.99");
        assertThat(line(batteries, office)).as("found though the receipt reads AA").isEqualTo("AA BATTERIES 4PK");

        // equal matches: the newest transaction first
        JsonNode milk = read("/api/transactions", "receiptWords", "oat milk");
        assertThat(ids(milk)).containsExactly(soap, grocery);
        assertThat(line(milk, soap)).isEqualTo("OAT MILK 1L 4.29");

        // two words on two different lines of one receipt
        JsonNode both = read("/api/transactions", "receiptWords", "sourdough, milk!");
        assertThat(ids(both)).containsExactly(grocery);
        assertThat(read("/api/transactions", "receiptWords", "milk dishwasher").get("items")).isEmpty();
        assertThat(read("/api/transactions", "receiptWords", "zebra crossing").get("total").asLong()).isZero();
    }

    @Test
    void theSearchWorksWithTheOtherFiltersAndAReceiptFilterAloneNeedsNoWords() throws Exception {
        jdbc.update("UPDATE txn SET tax_deductible = true, tax_type = 'MEDICAL', tax_source = 'USER' WHERE id IN (?, ?)",
                grocery, bare);
        rows.categorize(soap, "Groceries", "USER");

        assertThat(ids(read("/api/transactions", "receiptWords", "oat milk", "from", "2026-01-01", "to",
                "2026-12-31"))).as("a year").containsExactly(soap);
        assertThat(ids(read("/api/transactions", "receiptWords", "oat milk", "from", "2025-06-01", "to",
                "2025-06-30"))).as("a month").containsExactly(grocery);
        assertThat(ids(read("/api/transactions", "receiptWords", "oat milk", "taxDeductible", "true")))
                .containsExactly(grocery);
        assertThat(ids(read("/api/transactions", "receiptWords", "oat milk", "categoryId",
                String.valueOf(rows.categoryId("Groceries"))))).containsExactly(soap);
        assertThat(ids(read("/api/transactions", "receiptWords", "oat milk", "hasReceipt", "true")))
                .containsExactly(soap, grocery);

        JsonNode with = read("/api/transactions", "hasReceipt", "true");
        assertThat(ids(with)).as("newest first, as ever").containsExactly(soap, office, grocery, appliance);
        assertThat(with.get("items").get(0).has("receiptLine")).as("no words, no line").isFalse();
        assertThat(ids(read("/api/transactions", "hasReceipt", "false"))).contains(bare)
                .doesNotContain(soap, office, grocery, appliance);
        assertThat(ids(read("/api/transactions", "hasReceipt", "false", "taxDeductible", "true")))
                .as("marked, and no receipt").containsExactly(bare);
        assertThat(ids(read("/api/transactions", "receiptWords", "   ", "hasReceipt", "true"))).hasSize(4);
        assertThat(read("/api/transactions").get("items").get(0).has("receiptLine")).isFalse();

        assertThat(status("/api/transactions", "receiptWords", "oat", "hasReceipt", "false")).isEqualTo(400);
        assertThat(status("/api/transactions", "receiptWords", "%%% ---")).isEqualTo(400);
        assertThat(status("/api/transactions", "receiptWords", "x".repeat(61))).isEqualTo(400);
    }

    @Test
    void aSearchPagesThroughItsRankedMatchesAndLogsNeitherTheWordsNorALine(CapturedOutput output) throws Exception {
        List<Long> more = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            long txn = rows.txn("ZELKOVA MARKET", "-" + i + ".00", "2024-01-0" + i);
            ReceiptTextFixture.attach(jdbc, txn, List.of("RYE CRISPBREAD 250G"));
            more.add(txn);
        }

        JsonNode first = read("/api/transactions", "receiptWords", "crispbread", "size", "3");
        JsonNode third = read("/api/transactions", "receiptWords", "crispbread", "size", "3", "page", "2");

        assertThat(first.get("total").asLong()).isEqualTo(7);
        assertThat(ids(first)).containsExactly(more.get(6), more.get(5), more.get(4));
        assertThat(ids(third)).containsExactly(more.get(0));
        assertThat(line(third, more.get(0))).isEqualTo("RYE CRISPBREAD 250G");
        assertThat(output.getAll()).doesNotContainIgnoringCase("crispbread");
    }

    // ------------------------------------------------------------------ what a tool and a citation read

    @Test
    void theDrillDownFiltersAtTheToolFloorAndReturnsWhetherAReceiptIsThereAndNothingOfIt() throws Exception {
        JsonNode strict = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12", "receiptWords",
                "dishwsr");
        assertThat(ids(strict)).as("the weak DISH SOAP match is the app's only").containsExactly(appliance);
        assertThat(strict.get("total").get("count").asInt()).isEqualTo(1);
        assertThat(strict.get("total").get("moneyOut").asString()).isEqualTo("-689.00");
        assertThat(strict.get("items").get(0).propertyNames()).containsExactly("id", "accountId", "txnDate", "amount",
                "merchant", "category", "bucket", "hasReceipt");
        assertThat(strict.get("items").get(0).get("hasReceipt").asBoolean()).isTrue();
        assertThat(strict.toString()).doesNotContain("DISHWASHER").doesNotContain("BOSCH").doesNotContain("Line")
                .doesNotContain("score").doesNotContain("similarity");

        JsonNode milk = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12", "receiptWords",
                "oat milk");
        assertThat(ids(milk)).as("newest first: no order by how well it matched").containsExactly(soap, grocery);
        JsonNode batteries = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12", "receiptWords",
                "aa batteries");
        assertThat(ids(batteries)).as("newest first, though the older one is the better match")
                .containsExactly(office, grocery);

        JsonNode without = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12", "hasReceipt",
                "false");
        assertThat(ids(without)).contains(bare).doesNotContain(appliance, grocery, office, soap);
        assertThat(without.get("items").get(0).get("hasReceipt").asBoolean()).isFalse();
        JsonNode with = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12", "hasReceipt", "true");
        assertThat(ids(with)).containsExactly(soap, office, grocery, appliance);

        JsonNode plain = read("/api/analytics/transactions", "from", "2025-01", "to", "2026-12");
        assertThat(plain.get("items").get(0).has("hasReceipt")).as("an unfiltered list says nothing about receipts")
                .isFalse();
        assertThat(plain.toString()).doesNotContain("eceipt");

        assertThat(status("/api/analytics/transactions", "receiptWords", "oat", "hasReceipt", "false")).isEqualTo(400);
        assertThat(status("/api/analytics/transactions", "receiptWords", "!!!")).isEqualTo(400);
    }
}
