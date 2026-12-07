package com.finalysis.chat.eval;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.citation.Citation;
import com.finalysis.chat.citation.CitationResolver;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.TaxMarkFixture;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code list_transactions} and {@code get_yearly_totals} with {@code taxDeductible} and {@code taxType}
 * (docs/plans/phase-10.md §18.4), on the two editions of the sample data with the evaluation's fixed marks
 * ({@link TaxMarkFixture}): the figures the dev set's tax questions expect are what the tools return; the two tools
 * and the endpoints they wrap agree; a cited total's drill-down lists exactly the marked rows; the result echoes the
 * filter and gains nothing else; the note never appears in what is sent; and without the parameters a result has no
 * tax field at all, which {@link Edition1ToolResultsTest}'s unchanged hash shows for all 41 pinned results. No model.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
@Tag(BuildLevels.SLOW)
class TaxMarkToolResultsTest {

    private final ChatEvalSeeder seeder;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final CitationResolver citations;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;
    private final MockMvc mockMvc;

    TaxMarkToolResultsTest(ChatEvalSeeder seeder, ToolExecutor executor, OutboundTurnFactory turns,
                           CitationResolver citations, JsonMapper json, JdbcTemplate jdbc, MockMvc mockMvc) {
        this.seeder = seeder;
        this.executor = executor;
        this.turns = turns;
        this.citations = citations;
        this.json = json;
        this.jdbc = jdbc;
        this.mockMvc = mockMvc;
    }

    @AfterEach
    void clear() {
        seeder.clear();
    }

    private JsonNode ok(String tool, String arguments, OutboundTurn turn) {
        ToolOutcome outcome = executor.execute(new ToolCall(tool, arguments), turn);
        assertThat(outcome.status()).as("%s %s: %s", tool, arguments, outcome.json()).isEqualTo(ToolStatus.OK);
        return json.readTree(outcome.json()).get("result");
    }

    private JsonNode endpoint(String path, String... params) throws Exception {
        var request = get(path);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return json.readTree(mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void onEdition1TheMarkedRowsOf2026AreListedAndTotalledAndTheNoteNeverLeaves() throws Exception {
        seeder.seed("SAMPLE");
        jdbc.update("UPDATE txn SET tax_note = 'NOTE-CANARY ask Dana' WHERE tax_deductible");
        OutboundTurn turn = turns.start();

        JsonNode listed = ok("list_transactions",
                "{\"from\": \"2026-01\", \"to\": \"2026-12\", \"taxDeductible\": true, \"limit\": 25}", turn);
        assertThat(listed.get("total").get("moneyOut").asString()).isEqualTo("-175.85");
        assertThat(listed.get("total").get("count").asInt()).isEqualTo(6);
        assertThat(listed.get("items")).hasSize(6);
        assertThat(listed.get("truncated").asBoolean()).isFalse();
        assertThat(listed.get("taxDeductible").asBoolean()).as("the result says which filter it applied").isTrue();
        assertThat(listed.has("taxType")).isFalse();
        assertThat(listed.get("items").get(0).propertyNames()).as("a row has the fields it had before the mark")
                .containsExactly("ref", "date", "amount", "merchant", "category", "bucket", "account");

        JsonNode yearly = ok("get_yearly_totals", "{\"fromYear\": 2026, \"toYear\": 2026, \"taxDeductible\": true}",
                turn);
        assertThat(yearly.get("total").get("spent").asString()).isEqualTo("175.85");
        assertThat(yearly.get("total").get("spentCount").asInt()).isEqualTo(6);
        assertThat(yearly.get("years").get(0).get("spent").asString()).isEqualTo("175.85");
        assertThat(yearly.get("taxDeductible").asBoolean()).isTrue();

        JsonNode medical = ok("get_yearly_totals", "{\"fromYear\": 2026, \"toYear\": 2026, \"taxType\": \"MEDICAL\"}",
                turn);
        assertThat(medical.get("total").get("spent").asString()).as("a type alone means marked").isEqualTo("175.85");
        assertThat(medical.get("taxType").asString()).isEqualTo("MEDICAL");
        assertThat(medical.get("taxDeductible").asBoolean()).isTrue();
        JsonNode charity = ok("list_transactions", "{\"taxType\": \"CHARITABLE_DONATION\", \"limit\": 25}", turn);
        assertThat(charity.get("total").get("count").asInt()).as("no row has that type").isZero();
        JsonNode unmarked = ok("list_transactions",
                "{\"month\": \"2026-06\", \"taxDeductible\": false, \"limit\": 1}", turn);
        JsonNode june = ok("list_transactions", "{\"month\": \"2026-06\", \"limit\": 1}", turn);
        assertThat(unmarked.get("total").get("count").asInt()).as("June without its one marked row")
                .isEqualTo(june.get("total").get("count").asInt() - 1);

        // the tools against the endpoints they wrap
        assertThat(endpoint("/api/analytics/transactions", "from", "2026-01", "to", "2026-12", "taxDeductible",
                "true").get("total").get("moneyOut").asString()).isEqualTo("-175.85");
        assertThat(endpoint("/api/analytics/years", "fromYear", "2026", "toYear", "2026", "taxType", "MEDICAL")
                .get("total").get("spent").asString()).isEqualTo("175.85");
        assertThat(endpoint("/api/analytics/years", "fromYear", "2026", "toYear", "2026").get("total").get("spent")
                .asString()).as("the same endpoint without the filter is every row").isNotEqualTo("175.85");

        // what is sent never holds the note, and a result without the parameters has no tax field
        for (JsonNode sent : List.of(listed, yearly, medical, charity, unmarked)) {
            assertThat(sent.toString()).doesNotContain("NOTE-CANARY").doesNotContain("Dana").doesNotContain("taxNote");
        }
        assertThat(june.toString()).doesNotContain("tax");
        assertThat(ok("get_yearly_totals", "{}", turn).toString()).doesNotContain("tax");

        // a type among the unmarked rows is the model's to correct
        ToolOutcome conflict = executor.execute(new ToolCall("get_yearly_totals",
                "{\"taxDeductible\": false, \"taxType\": \"MEDICAL\"}"), turn);
        assertThat(conflict.status()).isNotEqualTo(ToolStatus.OK);
        assertThat(conflict.json()).contains("taxType");
        assertThat(executor.execute(new ToolCall("list_transactions",
                "{\"taxDeductible\": false, \"taxType\": \"MEDICAL\", \"limit\": 5}"), turn).status())
                .isNotEqualTo(ToolStatus.OK);
        assertThat(executor.execute(new ToolCall("list_transactions",
                "{\"taxType\": \"IRS_APPROVED\", \"limit\": 5}"), turn).status()).isNotEqualTo(ToolStatus.OK);

        // the cited total opens exactly the marked rows
        String marker = "[" + yearly.get("total").get("ref").asString() + "]";
        Citation.Total cited = (Citation.Total) citations.citeFallback("Marked " + marker, turn.refs()).citations()
                .getFirst();
        assertThat(cited.label()).contains("Tax deductible (marked by you)");
        Citation.DrillDown spent = cited.drillDowns().stream()
                .filter(d -> "SPENT".equals(d.params().get("measure"))).findFirst().orElseThrow();
        assertThat(spent.params()).containsEntry("taxDeductible", "true");
        assertThat(spent.total().count()).isEqualTo(6);
        assertThat(spent.total().moneyOut()).isEqualByComparingTo("-175.85");
    }

    @Test
    void onEdition2TheThreeTaxQuestionsFiguresAreWhatTheToolsReturn() throws Exception {
        seeder.seed(ChatEvalEdition.EDITION_2);
        OutboundTurn turn = turns.start();

        // "Show my tax-deductible expenses for 2023"
        JsonNode shown = ok("list_transactions",
                "{\"from\": \"2023-01\", \"to\": \"2023-12\", \"taxDeductible\": true, \"limit\": 25}", turn);
        assertThat(shown.get("total").get("moneyOut").asString()).isEqualTo("-813.97");
        assertThat(shown.get("total").get("count").asInt()).isEqualTo(13);
        assertThat(shown.get("items")).hasSize(13);
        assertThat(shown.get("truncated").asBoolean()).as("the whole year's marks fit one result").isFalse();

        // "How much did I mark as deductible in 2024?"
        JsonNode marked = ok("get_yearly_totals", "{\"fromYear\": 2024, \"toYear\": 2024, \"taxDeductible\": true}",
                turn);
        assertThat(marked.get("total").get("spent").asString()).isEqualTo("620.34");
        assertThat(marked.get("total").get("spentCount").asInt()).isEqualTo(9);

        // "How much did I give to charity in 2022?"
        JsonNode charity = ok("get_yearly_totals",
                "{\"fromYear\": 2022, \"toYear\": 2022, \"taxType\": \"CHARITABLE_DONATION\"}", turn);
        assertThat(charity.get("total").get("spent").asString()).isEqualTo("142.99");
        assertThat(charity.get("total").get("spentCount").asInt()).isEqualTo(5);
        assertThat(ok("get_yearly_totals", "{\"fromYear\": 2022, \"toYear\": 2022, \"taxDeductible\": true}", turn)
                .get("total").get("spent").asString()).as("everything marked in 2022").isEqualTo("215.24");

        // over the ten years: one row a year, summed in SQL, with the marked years only
        JsonNode all = ok("get_yearly_totals", "{\"taxDeductible\": true}", turn);
        assertThat(all.get("total").get("spentCount").asInt()).isEqualTo(TaxMarkFixture.EDITION_2_ROWS);
        for (JsonNode sent : List.of(shown, marked, charity, all)) {
            assertThat(sent.toString()).as("the fixture's note is never sent").doesNotContain("Dana")
                    .doesNotContain("FSA");
        }
    }
}
