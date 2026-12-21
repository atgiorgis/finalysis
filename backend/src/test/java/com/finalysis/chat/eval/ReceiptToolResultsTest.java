package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.citation.Citation;
import com.finalysis.chat.citation.CitationResolver;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.ReceiptTextFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code list_transactions} with {@code receiptWords} and {@code hasReceipt} (docs/plans/phase-10.md §26), on
 * edition 1 of the sample data with the evaluation's five receipts ({@link ReceiptTextFixture}): the figures the
 * dev set's receipt questions expect are what the tool returns; a result is transactions and {@code hasReceipt},
 * newest first, and nothing of a receipt; a weak match is not a tool's; more matches than rows is said; the words
 * are redacted like search text and nothing is embedded; a cited total opens the same rows. No model.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
class ReceiptToolResultsTest {

    private final ChatEvalSeeder seeder;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final CitationResolver citations;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;

    ReceiptToolResultsTest(ChatEvalSeeder seeder, ToolExecutor executor, OutboundTurnFactory turns,
                           CitationResolver citations, JsonMapper json, JdbcTemplate jdbc) {
        this.seeder = seeder;
        this.executor = executor;
        this.turns = turns;
        this.citations = citations;
        this.json = json;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void sampleDataWithItsReceipts() throws Exception {
        seeder.seed("SAMPLE");
    }

    @AfterEach
    void clear() {
        seeder.clear();
    }

    private JsonNode ok(String arguments, OutboundTurn turn) {
        ToolOutcome outcome = executor.execute(new ToolCall("list_transactions", arguments), turn);
        assertThat(outcome.status()).as("%s: %s", arguments, outcome.json()).isEqualTo(ToolStatus.OK);
        return json.readTree(outcome.json()).get("result");
    }

    private static List<String> amounts(JsonNode result) {
        List<String> amounts = new ArrayList<>();
        result.get("items").forEach(item -> amounts.add(item.get("amount").asString()));
        return amounts;
    }

    private static void holdsNothingOfAReceipt(JsonNode result) {
        assertThat(result.toString()).doesNotContainIgnoringCase("dishwashr").doesNotContainIgnoringCase("bosch")
                .doesNotContainIgnoringCase("install kit").doesNotContainIgnoringCase("oat milk")
                .doesNotContainIgnoringCase("sourdough").doesNotContainIgnoringCase("batteries")
                .doesNotContainIgnoringCase("copay").doesNotContainIgnoringCase("vitamin")
                .doesNotContainIgnoringCase("bandages").doesNotContain("\"line").doesNotContain("score")
                .doesNotContain("similarity").doesNotContain("snippet").doesNotContain("receiptWords");
    }

    @Test
    void theFiveReceiptsAreOnTheirRowsAndWordsOfTheirsAreInNoDescription() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt", Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_text WHERE state = 'NO_TEXT'",
                Integer.class)).isEqualTo(1);
        for (String canary : ReceiptTextFixture.SAMPLE_CANARIES) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM txn WHERE raw_description ILIKE ? "
                    + "OR merchant ILIKE ?", Integer.class, "%" + canary + "%", "%" + canary + "%"))
                    .as("%s is a receipt's word only: an answer can't have it from a description", canary).isZero();
        }
    }

    @Test
    void anItemWordFindsItsTransactionAndTheResultIsTheTransactionOnly() {
        OutboundTurn turn = turns.start();

        JsonNode milk = ok("{\"receiptWords\": \"oat milk\", \"limit\": 25}", turn);

        assertThat(amounts(milk)).as("d-r01").containsExactly("-66.94");
        assertThat(milk.get("total").get("count").asInt()).isEqualTo(1);
        assertThat(milk.get("total").get("moneyOut").asString()).isEqualTo("-66.94");
        assertThat(milk.get("truncated").asBoolean()).isFalse();
        JsonNode row = milk.get("items").get(0);
        assertThat(row.propertyNames()).as("a row: what it had, and whether it has a receipt")
                .containsExactly("ref", "date", "amount", "merchant", "category", "bucket", "account", "hasReceipt");
        assertThat(row.get("date").asString()).isEqualTo("2026-04-04");
        assertThat(row.get("hasReceipt").asBoolean()).isTrue();
        assertThat(row.get("category").asString()).isEqualTo("Groceries");
        assertThat(row.get("account").asString()).matches("CARD-\\d");
        assertThat(milk.propertyNames()).as("the result has the fields it had").containsExactly("ref", "from", "to",
                "total", "items", "truncated");
        holdsNothingOfAReceipt(milk);
        assertThat(turn.embeddingRequests()).as("nothing was embedded and no model was asked").isZero();
    }

    @Test
    void aCloseSpellingFindsTheApplianceAndAWeakMatchIsNotATools() {
        OutboundTurn turn = turns.start();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_line "
                + "WHERE to_tsvector('simple', line) @@ plainto_tsquery('simple', 'dishwasher')", Integer.class))
                .as("no receipt has the word itself: the till printed DISHWASHR").isZero();

        JsonNode dishwasher = ok("{\"receiptWords\": \"dishwasher\", \"limit\": 25}", turn);

        assertThat(amounts(dishwasher)).as("d-r02").containsExactly("-899.99");
        assertThat(dishwasher.get("items").get(0).get("date").asString()).isEqualTo("2026-08-22");
        holdsNothingOfAReceipt(dishwasher);

        // "copay" is on the pharmacy receipt; a second receipt has COPY PAPER, close enough for the app only
        long other = jdbc.queryForObject("SELECT id FROM txn WHERE amount < 0 AND starts_with(raw_description, "
                + "'TARGET') ORDER BY txn_date, id LIMIT 1", Long.class);
        ReceiptTextFixture.attach(jdbc, other, List.of("COPY PAPER A4"));
        JsonNode copay = ok("{\"receiptWords\": \"copay\", \"limit\": 25}", turn);
        assertThat(amounts(copay)).as("the whole word only").containsExactly("-13.54");
        assertThat(ok("{\"receiptWords\": \"zebra crossing\", \"limit\": 25}", turn).get("total").get("count")
                .asInt()).isZero();
        assertThat(turn.embeddingRequests()).isZero();
    }

    @Test
    void theMarkedExpensesWithoutAReceiptAreListedAndAReceiptWithoutTextIsStillAReceipt() {
        OutboundTurn turn = turns.start();

        JsonNode none = ok("{\"from\": \"2026-01\", \"to\": \"2026-12\", \"taxDeductible\": true, "
                + "\"hasReceipt\": false, \"limit\": 25}", turn);

        assertThat(none.get("total").get("count").asInt()).as("d-r03").isEqualTo(3);
        assertThat(none.get("total").get("moneyOut").asString()).isEqualTo("-109.21");
        assertThat(amounts(none)).as("newest first").containsExactly("-38.38", "-40.77", "-30.06");
        none.get("items").forEach(item -> assertThat(item.get("hasReceipt").asBoolean()).isFalse());
        assertThat(none.get("taxDeductible").asBoolean()).isTrue();

        JsonNode with = ok("{\"from\": \"2026-01\", \"to\": \"2026-12\", \"taxDeductible\": true, "
                + "\"hasReceipt\": true, \"limit\": 25}", turn);
        assertThat(amounts(with)).as("the one whose receipt had no readable text among them")
                .containsExactly("-25.95", "-27.15", "-13.54");
        JsonNode all = ok("{\"hasReceipt\": true, \"limit\": 25}", turn);
        assertThat(all.get("total").get("count").asInt()).isEqualTo(5);
        holdsNothingOfAReceipt(none);
        holdsNothingOfAReceipt(all);

        // the cited total opens exactly those rows
        String marker = "[" + none.get("ref").asString() + "]";
        Citation.Total cited = (Citation.Total) citations.citeFallback("Three " + marker, turn.refs()).citations()
                .getFirst();
        assertThat(cited.label()).contains("Tax deductible (marked by you)").contains("Without a receipt");
        Citation.DrillDown drill = cited.drillDowns().getFirst();
        assertThat(drill.params()).containsEntry("hasReceipt", "false").containsEntry("taxDeductible", "true");
        assertThat(drill.total().count()).isEqualTo(3);
        assertThat(drill.total().moneyOut()).isEqualByComparingTo("-109.21");

        JsonNode milk = ok("{\"receiptWords\": \"oat milk\", \"limit\": 5}", turn);
        Citation.Total words = (Citation.Total) citations.citeFallback("One [" + milk.get("ref").asString() + "]",
                turn.refs()).citations().getFirst();
        assertThat(words.label()).contains("Receipt has: OAT MILK");
        assertThat(words.drillDowns().getFirst().params()).containsEntry("receiptWords", "OAT MILK")
                .doesNotContainKey("hasReceipt");
        assertThat(words.drillDowns().getFirst().total().count()).isEqualTo(1);
    }

    @Test
    void moreMatchesThanRowsIsSaidAndTheRowsAreNewestFirstWhateverMatchedBest() {
        List<Long> groceries = jdbc.queryForList("SELECT id FROM txn WHERE amount < 0 AND starts_with(raw_description, "
                + "'SAFEWAY') ORDER BY txn_date, id", Long.class);
        assertThat(groceries).hasSizeGreaterThan(8);
        // the oldest has the words exactly; the others a close spelling of them
        ReceiptTextFixture.attach(jdbc, groceries.getFirst(), List.of("PLUM JAM 340G"));
        groceries.stream().skip(1).limit(7).forEach(txn -> ReceiptTextFixture.attach(jdbc, txn, List.of("PLUM JAMM")));
        OutboundTurn turn = turns.start();

        JsonNode jam = ok("{\"receiptWords\": \"plum jam\", \"limit\": 3}", turn);

        assertThat(jam.get("total").get("count").asInt()).isEqualTo(8);
        assertThat(jam.get("items")).hasSize(3);
        assertThat(jam.get("truncated").asBoolean()).as("so Corgi can ask for a narrower period").isTrue();
        List<String> dates = new ArrayList<>();
        jam.get("items").forEach(item -> dates.add(item.get("date").asString()));
        assertThat(dates).as("newest first: the exact match, the oldest, is not among the first three")
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
        String oldest = jdbc.queryForObject("SELECT txn_date::text FROM txn WHERE id = ?", String.class,
                groceries.getFirst());
        assertThat(dates).doesNotContain(oldest);
        assertThat(ok("{\"receiptWords\": \"plum jam\", \"limit\": 25}", turn).get("truncated").asBoolean()).isFalse();
    }

    @Test
    void theWordsAreRedactedLikeSearchTextAndRefusedWhenTheyMayNotBeUsedAndConflictsAreErrors() {
        OutboundTurn turn = turns.start();

        // The same redaction and the same checks as search_transactions' query: whatever that does with a text
        // (refuse it, or use it with the secret taken out), the receipt words do the same.
        int refusals = 0;
        for (String text : List.of("card 4111111111111111", "<script>alert(1)</script>", "someone@example.com",
                "acct 0047391001 milk", "oat milk")) {
            ToolOutcome words = executor.execute(new ToolCall("list_transactions",
                    "{\"receiptWords\": \"" + text + "\", \"limit\": 5}"), turn);
            ToolOutcome search = executor.execute(new ToolCall("search_transactions",
                    "{\"query\": \"" + text + "\", \"limit\": 5}"), turns.start());
            assertThat(words.status() == ToolStatus.OK).as("%s: as the search text is treated", text)
                    .isEqualTo(search.status() == ToolStatus.OK);
            assertThat(words.json()).as(text).doesNotContain("4111111111111111").doesNotContain("example.com")
                    .doesNotContain("script").doesNotContain("0047391001");
            refusals += words.status() == ToolStatus.OK ? 0 : 1;
            if (words.status() != ToolStatus.OK) {
                assertThat(words.json()).contains("receiptWords");
            }
        }
        assertThat(refusals).as("some of these may not be used at all").isBetween(1, 4);
        String label = ((Citation.Total) citations.citeFallback("x [" + ok("{\"receiptWords\": "
                + "\"oat milk 4111111111111111\", \"limit\": 5}", turn).get("ref").asString() + "]", turn.refs())
                .citations().getFirst()).label();
        assertThat(label).as("what was matched is the redacted text").contains("OAT MILK")
                .doesNotContain("4111111111111111");
        for (String invalid : List.of("{\"receiptWords\": \"x\", \"limit\": 5}",
                "{\"receiptWords\": \"" + "x".repeat(61) + "\", \"limit\": 5}",
                "{\"receiptWords\": 7, \"limit\": 5}",
                "{\"receiptWords\": \"oat milk\", \"hasReceipt\": false, \"limit\": 5}",
                "{\"hasReceipt\": \"yes\", \"limit\": 5}")) {
            assertThat(executor.execute(new ToolCall("list_transactions", invalid), turn).status()).as(invalid)
                    .isNotEqualTo(ToolStatus.OK);
        }
        assertThat(ok("{\"receiptWords\": \"oat milk\", \"hasReceipt\": true, \"limit\": 5}", turn).get("total")
                .get("count").asInt()).isEqualTo(1);
        assertThat(ok("{\"month\": \"2026-06\", \"limit\": 1}", turn).toString())
                .as("a call without the parameters says nothing about receipts").doesNotContain("eceipt");
        assertThat(turn.embeddingRequests()).isZero();
    }
}
