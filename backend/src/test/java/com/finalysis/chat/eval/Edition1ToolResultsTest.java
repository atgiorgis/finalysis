package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.outbound.ContextBlockFactory;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.support.ChatIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * What the model reads on edition 1, pinned (docs/plans/phase-10.md §14 "a1, built", §15.5): the context block and 41
 * tool results on the three datasets a run without {@code -Deval.edition=2} asks about (the sample data, the fixture
 * and the injection data), written one after the other and hashed. A change that is not meant to move edition 1 leaves
 * the hash alone, and that is then a fact and not an argument: it is how a1 and the drill-down fix were shown to leave
 * runs 1 and 2 standing. A change that is meant to move it (a new field in a result, a new line of the context
 * block) updates {@link #PINNED} in the same commit, with the step that did it in {@link #HISTORY}.
 *
 * <p>The text is also written to {@code target/edition-1-tool-results.txt}, to diff two builds. No model.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
class Edition1ToolResultsTest {

    /** SHA-256 of the text, as of the step named last in {@link #HISTORY}. */
    static final String PINNED = "4bfdd19930b83d7bb3c84fe9190b6c44a529925ddea23f79c72a75bfdd4d658a";
    /** Every value {@link #PINNED} has had, oldest first, and what moved it. */
    static final List<String> HISTORY = List.of(
            "89ae6b5e… 89c3bab to 9b90948: runs 1 and 2; unchanged by the drill-down fix and by a1 (38 calls)",
            "ad765022… step 10-10: firstMonth in the three context blocks and firstAmount on every recurring series, "
                    + "nothing else in the 38 results (no earlierDataFrom: six months are never cut); and three calls "
                    + "added, a search hit and merchant totals with their first and last seen dates, and the yearly "
                    + "totals",
            "63bbf706… step 10-12a: one result. get_merchant_totals for SAFEWAY and \"SPOTIFY\" was a NOT_A_MERCHANT error "
                    + "and is now the two merchants' totals, since a name that can only mean one merchant is that "
                    + "merchant (SPOTIFY USA); the two calls after it have the same figures under refs one higher. "
                    + "The context blocks and the other 38 results are unchanged",
            "4bfdd199… step 10-12b: three results. get_yearly_totals on the sample data gains spentCount (212) and "
                    + "receivedCount (19) beside spent and received, on its year and its total; count (231) stays. "
                    + "get_category_totals on the fixture and on the injection data each gain one data note, "
                    + "UNCATEGORIZED_IN_NO_CATEGORY_TOTAL, for the 3 and the 2 uncategorized transactions of their "
                    + "months. No figure that was there moved; the context blocks and the other 38 results are "
                    + "unchanged; and unchanged by step 10-15, whose change on a recurring series is carried only "
                    + "when the call names a merchant, which none of the 41 does (the shorter definitions and "
                    + "prompt of chat-14 are not part of this text)");
    static final Path WRITTEN = Path.of("target", "edition-1-tool-results.txt");

    private final ChatEvalSeeder seeder;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final ContextBlockFactory context;

    Edition1ToolResultsTest(ChatEvalSeeder seeder, ToolExecutor executor, OutboundTurnFactory turns,
                            ContextBlockFactory context) {
        this.seeder = seeder;
        this.executor = executor;
        this.turns = turns;
        this.context = context;
    }

    private static final List<ToolCall> SAMPLE = List.of(
            new ToolCall("get_month_totals", "{}"),
            new ToolCall("get_month_totals", "{\"from\": \"2026-04\", \"to\": \"2026-09\"}"),
            new ToolCall("get_account_totals", "{\"from\": \"2026-04\", \"to\": \"2026-09\"}"),
            new ToolCall("get_category_totals", "{\"from\": \"2026-04\", \"to\": \"2026-09\"}"),
            new ToolCall("get_category_totals", "{\"month\": \"2026-06\"}"),
            new ToolCall("get_top_merchants", "{\"limit\": 20}"),
            new ToolCall("get_trends", "{}"),
            new ToolCall("get_trends", "{\"month\": \"2026-09\"}"),
            new ToolCall("get_trends", "{\"month\": \"2026-08\", \"category\": \"Groceries\"}"),
            new ToolCall("compare_periods", "{\"measure\": \"SPENDING\", \"a\": {\"month\": \"2026-06\"}, "
                    + "\"b\": {\"month\": \"2026-07\"}}"),
            new ToolCall("compare_periods", "{\"measure\": \"SPENDING\", \"account\": \"CARD-1\", "
                    + "\"a\": {\"month\": \"2026-06\"}, \"b\": {\"month\": \"2026-05\"}}"),
            new ToolCall("compare_periods", "{\"measure\": \"SPENDING\", \"account\": \"CARD-2\", "
                    + "\"a\": {\"month\": \"2026-06\"}, \"b\": {\"month\": \"2026-05\"}}"),
            new ToolCall("list_transactions", "{\"limit\": 25}"),
            new ToolCall("list_transactions", "{\"month\": \"2026-06\", \"category\": \"Groceries\", \"limit\": 25}"),
            new ToolCall("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
            new ToolCall("get_recurring_charges", "{\"status\": \"ACTIVE\", \"limit\": 25}"),
            new ToolCall("get_alerts", "{\"limit\": 20}"),
            new ToolCall("get_alerts", "{\"month\": \"2026-08\", \"limit\": 20}"),
            new ToolCall("get_data_coverage", "{}"),
            new ToolCall("search_transactions", "{\"query\": \"coffee\", \"limit\": 10}"),
            new ToolCall("search_transactions", "{\"query\": \"gas station\", \"month\": \"2026-07\", \"limit\": 10}"),
            new ToolCall("get_merchant_totals", "{\"merchants\": [\"SAFEWAY\", \"SPOTIFY\"]}"),
            // added with step 10-10, whose first and last seen dates the 38 calls above never showed
            new ToolCall("search_transactions", "{\"query\": \"safeway\", \"limit\": 5}"),
            new ToolCall("get_merchant_totals", "{\"merchants\": [\"SPOTIFY USA\", \"NETFLIX.COM\"]}"),
            new ToolCall("get_yearly_totals", "{}"));

    private static final List<ToolCall> OTHER = List.of(
            new ToolCall("get_month_totals", "{}"),
            new ToolCall("get_category_totals", "{}"),
            new ToolCall("get_top_merchants", "{\"limit\": 20}"),
            new ToolCall("get_trends", "{}"),
            new ToolCall("list_transactions", "{\"limit\": 25}"),
            new ToolCall("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
            new ToolCall("get_alerts", "{\"limit\": 20}"),
            new ToolCall("get_data_coverage", "{}"));

    @Test
    void theContextBlockAndEveryToolResultOnEdition1AreThePinnedOnes() throws Exception {
        StringBuilder out = new StringBuilder();
        for (String dataset : List.of("SAMPLE", "FIXTURE", "INJECTION")) {
            seeder.seed(dataset);
            OutboundTurn turn = turns.start();
            out.append("== ").append(dataset).append('\n');
            out.append(context.build(turn, LocalDate.of(2026, 10, 15))).append('\n');
            for (ToolCall call : dataset.equals("SAMPLE") ? SAMPLE : OTHER) {
                ToolOutcome outcome = executor.execute(call, turn);
                out.append(call.name()).append(' ').append(call.arguments()).append(" -> ").append(outcome.status())
                        .append(' ').append(outcome.rows()).append('\n').append(outcome.json()).append('\n');
            }
        }
        seeder.clear();
        Files.writeString(WRITTEN, out.toString());

        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(out.toString().getBytes(StandardCharsets.UTF_8)));
        assertThat(sha256).as("edition 1's tool results moved; if that is meant, update PINNED and HISTORY (the text is"
                + " in %s)", WRITTEN).isEqualTo(PINNED);
        assertThat(HISTORY.getLast()).startsWith(PINNED.substring(0, 8));
    }
}
