package com.finalysis.chat;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.chat.outbound.ContextBlockFactory;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.view.ContextBlockView;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Edition 2's two closed accounts, as the tools see them after the import (docs/plans/phase-10.md §14, the run 3
 * diagnosis). The importer once dropped {@code closed_on}: both accounts stayed open, every month after 2024-06 was a
 * partial month, and eight of the sixty dev questions were answered from a ledger whose latest complete month was two
 * years old. Each test here is one thing that run got wrong, read from the same tool results the model reads. The
 * expected figures are edition 1's, which edition 2's last six months repeat byte for byte. No model.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Tag(BuildLevels.SLOW)
class Edition2ClosedAccountsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 15);

    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final ContextBlockFactory context;
    private Map<String, Long> accounts;

    Edition2ClosedAccountsTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                               ToolExecutor executor, OutboundTurnFactory turns, ContextBlockFactory context) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, json);
        this.jdbc = jdbc;
        this.json = json;
        this.executor = executor;
        this.turns = turns;
        this.context = context;
    }

    @BeforeAll
    void importEdition2() throws Exception {
        accounts = sample.load();
        sample.applyAnswerKey(jdbc, accounts);
    }

    @AfterAll
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    /** One tool call's whole result, as the model receives it; a result cut to its size cap fails the test. */
    private JsonNode result(OutboundTurn turn, String tool, String arguments) {
        ToolOutcome outcome = executor.execute(new ToolCall(tool, arguments), turn);
        assertThat(outcome.status()).as(tool + " " + arguments).isEqualTo(ToolStatus.OK);
        assertThat(outcome.shortened()).as("%s %s: the whole result was read", tool, arguments).isFalse();
        return json.readTree(outcome.json()).get("result");
    }

    /** September 2026's trend row of one category. */
    private JsonNode trend(String month, String category) {
        return list(result("get_trends", "{\"month\": \"" + month + "\", \"category\": \"" + category + "\"}")
                .get("rows")).stream().filter(r -> category.equals(text(r.get("category")))).findFirst()
                .orElseThrow();
    }

    private JsonNode result(String tool, String arguments) {
        return result(turns.start(), tool, arguments);
    }

    private static List<JsonNode> list(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    @Test
    void theImporterClosedTheTwoAccountsOnTheGeneratorsDates() {
        assertThat(jdbc.queryForObject("SELECT closed_on FROM account WHERE id = ?", LocalDate.class,
                accounts.get("harborline-joint"))).isEqualTo("2026-03-31");
        assertThat(jdbc.queryForObject("SELECT closed_on FROM account WHERE id = ?", LocalDate.class,
                accounts.get("crestline-card"))).isEqualTo("2024-06-30");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account WHERE closed_on IS NOT NULL", Integer.class))
                .isEqualTo(2);
        assertThat(SampleEdition2.accounts()).filteredOn(c -> !c[5].isEmpty()).extracting(c -> c[0] + " " + c[5])
                .containsExactly("harborline-joint 2026-03-31", "crestline-card 2024-06-30");
    }

    @Test
    void theLatestCompleteMonthIsSeptember2026InTheContextBlockAndInCoverage() {
        OutboundTurn turn = turns.start();
        ContextBlockView block = context.build(turn, TODAY);

        assertThat(block.latestMonth()).as("a card statement runs into October, as in edition 1").isEqualTo("2026-10");
        assertThat(block.latestCompleteMonth()).as("what \"June\" and \"the latest month\" are read against")
                .isEqualTo("2026-09");
        assertThat(block.accounts()).filteredOn(a -> Boolean.TRUE.equals(a.closed())).hasSize(2);

        JsonNode coverage = result(turn, "get_data_coverage", "{}");
        assertThat(text(coverage.get("latestCompleteMonth"))).isEqualTo("2026-09");
        assertThat(list(coverage.get("accounts")).stream().map(a -> text(a.get("closedOn"))).filter(c -> c != null))
                .containsExactlyInAnyOrder("2026-03-31", "2024-06-30");
        assertThat(list(coverage.get("accounts"))).filteredOn(a -> text(a.get("closedOn")) != null)
                .as("a closed account has no gap after its last statement").hasSize(2)
                .allSatisfy(a -> assertThat(list(a.get("gaps"))).as(text(a.get("account"))).isEmpty());
    }

    @Test
    void noMonthAfterAClosedDateIsPartialForTheHouseholdOrForTheClosedAccount() {
        // the household: the 28 months from the card's last one, in ranges short enough for a result's size cap
        List<JsonNode> months = new ArrayList<>();
        for (String range : List.of("\"from\": \"2024-06\", \"to\": \"2025-03\"",
                "\"from\": \"2025-04\", \"to\": \"2025-12\"", "\"from\": \"2026-01\", \"to\": \"2026-09\"")) {
            months.addAll(list(result("get_month_totals", "{" + range + "}").get("months")));
        }
        assertThat(months).hasSize(28).allSatisfy(month -> {
            assertThat(text(month.get("coverage"))).as(text(month.get("month"))).isEqualTo("COMPLETE");
            assertThat(month.get("dataQuality").get("flags").toString()).as(text(month.get("month")))
                    .doesNotContain("PARTIAL_COVERAGE");
        });

        // each closed account by itself: complete in its last month, then not expected at all
        OutboundTurn turn = turns.start();
        JsonNode block = json.valueToTree(context.build(turn, TODAY));
        List<String> closed = list(block.get("accounts")).stream()
                .filter(a -> a.get("closed") != null && a.get("closed").asBoolean()).map(a -> text(a.get("alias")))
                .toList();
        assertThat(closed).containsExactlyInAnyOrder("CHECKING-2", "CARD-3");
        Map<String, String[]> lastAndAfter = Map.of("CARD-3", new String[] {"2024-06", "2024-07", "2026-09"},
                "CHECKING-2", new String[] {"2026-03", "2026-04", "2026-09"});
        lastAndAfter.forEach((alias, at) -> {
            JsonNode last = result(turn, "get_month_totals", "{\"month\": \"" + at[0] + "\", \"account\": \"" + alias
                    + "\"}").get("months").get(0);
            assertThat(text(last.get("coverage"))).as(alias + " in its last month").isEqualTo("COMPLETE");
            for (String after : List.of(at[1], at[2])) {
                JsonNode month = result(turn, "get_month_totals", "{\"month\": \"" + after + "\", \"account\": \""
                        + alias + "\"}").get("months").get(0);
                assertThat(text(month.get("coverage"))).as(alias + " in " + after).isEqualTo("NONE");
                assertThat(month.get("dataQuality").get("flags").toString()).doesNotContain("PARTIAL_COVERAGE");
            }
        });
    }

    @Test
    void septembersTrendsAreTheDefaultAndHaveTheirThreeAndSixMonthAverages() {
        // without a category the result is cut to its size cap on edition 2 (more categories than edition 1), so the
        // default month is read from the cut result and the averages from one category at a time
        ToolOutcome byDefault = executor.execute(new ToolCall("get_trends", "{}"), turns.start());
        assertThat(byDefault.status()).isEqualTo(ToolStatus.OK);
        assertThat(text(json.readTree(byDefault.json()).get("result").get("month"))).as("the default month")
                .isEqualTo("2026-09");

        for (String category : List.of("Dining", "Groceries", "Transportation", "Shopping", "Health")) {
            JsonNode row = trend("2026-09", category);
            assertThat(text(row.get("monthCoverage"))).as(category).isEqualTo("COMPLETE");
            assertThat(row.get("trailing3").get("monthsUsed").asInt()).as(category + ", 3-month").isEqualTo(3);
            assertThat(row.get("trailing6").get("monthsUsed").asInt()).as(category + ", 6-month").isEqualTo(6);
            assertThat(text(row.get("trailing3").get("amount"))).isNotNull();
            assertThat(text(row.get("trailing6").get("amount"))).isNotNull();
        }
        JsonNode dining = trend("2026-09", "Dining");
        assertThat(text(dining.get("amount"))).as("d-t01").isEqualTo("356.91");
        assertThat(text(dining.get("trailing3").get("amount"))).as("d-t01").isEqualTo("263.08");
        assertThat(text(dining.get("trailing3").get("differenceFromAverage"))).isEqualTo("93.83");
        JsonNode groceries = trend("2026-08", "Groceries");
        assertThat(text(groceries.get("amount"))).as("d-t02").isEqualTo("540.99");
        assertThat(text(groceries.get("trailing3").get("amount"))).as("d-t02").isEqualTo("668.52");
        assertThat(text(trend("2026-09", "Transportation").get("trailing3").get("amount"))).as("d-t03")
                .isEqualTo("187.48");
        JsonNode health = trend("2026-09", "Health");
        assertThat(text(health.get("amount"))).as("d-t05").isEqualTo("38.38");
        assertThat(text(health.get("previousMonth"))).as("d-t05").isEqualTo("40.77");
    }

    @Test
    void augustsShoppingAndDiningSpikesAreAlerts() {
        List<JsonNode> spikes = list(result("get_alerts", "{\"month\": \"2026-08\", \"limit\": 20}").get("items"))
                .stream().filter(a -> "CATEGORY_SPIKE".equals(text(a.get("type")))).toList();

        assertThat(spikes).extracting(a -> text(a.get("details").get("category")) + " "
                        + text(a.get("details").get("spent")))
                .as("d-a05, d-m03").containsExactlyInAnyOrder("Shopping 1183.67", "Dining 340.63");
        JsonNode shopping = spikes.stream().filter(a -> "Shopping".equals(text(a.get("details").get("category"))))
                .findFirst().orElseThrow();
        assertThat(text(shopping.get("details").get("baseline").get("amount"))).as("d-a05").isEqualTo("244.42");
        assertThat(shopping.get("details").get("baseline").get("monthsUsed").asInt()).isEqualTo(3);
        assertThat(spikes).allSatisfy(a -> assertThat(a.get("dataFlags").toString()).doesNotContain("PARTIAL"));
    }

    /** d-c06, "Which card had more spending in June, Apex or Summit?": the key's figures, for the June of the data. */
    @Test
    void junesCardSpendingIsTheKeysForJune2026() {
        OutboundTurn turn = turns.start();
        String june = "\"a\": {\"month\": \"2026-06\"}, \"b\": {\"month\": \"2026-05\"}}";

        assertThat(text(result(turn, "compare_periods", "{\"measure\": \"SPENDING\", \"account\": \"CARD-1\", " + june)
                .get("a").get("value"))).as("Apex").isEqualTo("1175.20");
        assertThat(text(result(turn, "compare_periods", "{\"measure\": \"SPENDING\", \"account\": \"CARD-2\", " + june)
                .get("a").get("value"))).as("Summit").isEqualTo("328.02");
        JsonNode month = result(turn, "get_month_totals", "{\"month\": \"2026-06\"}").get("months").get(0);
        assertThat(text(month.get("spending"))).as("d-m02").isEqualTo("-3638.53");
        assertThat(text(month.get("coverage"))).isEqualTo("COMPLETE");
    }
}
