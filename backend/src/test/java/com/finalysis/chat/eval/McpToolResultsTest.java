package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.mcp.McpCall;
import com.finalysis.mcp.McpCallLog;
import com.finalysis.mcp.McpSwitch;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.McpTestClient;
import com.finalysis.support.ReceiptTextFixture;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The second door returns what the first does (docs/plans/phase-10.md §23.4): on the sample data, a call through
 * {@code POST /mcp} returns, byte for byte, the JSON {@link ToolExecutor} gives the first call of a chat turn. Every
 * one of the 13 tools is called, with the account aliases, a merchant argument, a search (embedded by the test's
 * fake model) and two calls the executor refuses. No model answers anything here.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
class McpToolResultsTest {

    private static final List<ToolCall> CALLS = List.of(
            new ToolCall("get_month_totals", "{}"),
            new ToolCall("get_month_totals", "{\"from\":\"2026-04\",\"to\":\"2026-09\"}"),
            new ToolCall("get_account_totals", "{\"from\":\"2026-04\",\"to\":\"2026-09\"}"),
            new ToolCall("get_category_totals", "{\"month\":\"2026-06\"}"),
            new ToolCall("get_top_merchants", "{\"limit\":20}"),
            new ToolCall("get_trends", "{\"month\":\"2026-08\",\"category\":\"Groceries\"}"),
            new ToolCall("compare_periods", "{\"measure\":\"SPENDING\",\"account\":\"CARD-1\","
                    + "\"a\":{\"month\":\"2026-06\"},\"b\":{\"month\":\"2026-05\"}}"),
            new ToolCall("list_transactions", "{\"month\":\"2026-06\",\"category\":\"Groceries\",\"limit\":25}"),
            new ToolCall("list_transactions", "{\"account\":\"CHECKING-1\",\"limit\":5}"),
            new ToolCall("get_recurring_charges", "{\"status\":\"ALL\",\"limit\":25}"),
            new ToolCall("get_alerts", "{\"limit\":20}"),
            new ToolCall("get_data_coverage", "{}"),
            new ToolCall("search_transactions", "{\"query\":\"coffee\",\"limit\":10}"),
            new ToolCall("get_merchant_totals", "{\"merchants\":[\"SAFEWAY\",\"SPOTIFY\"]}"),
            new ToolCall("get_yearly_totals", "{}"),
            // receipt filters (step 10-20), on the loader's receipts: the same rows through both doors
            new ToolCall("list_transactions", "{\"receiptWords\":\"oat milk\",\"limit\":5}"),
            new ToolCall("list_transactions", "{\"receiptWords\":\"dishwasher\",\"limit\":5}"),
            new ToolCall("list_transactions", "{\"from\":\"2026-01\",\"to\":\"2026-12\","
                    + "\"taxDeductible\":true,\"hasReceipt\":false,\"limit\":25}"),
            // refused by the executor: the same error JSON through both doors
            new ToolCall("list_transactions", "{\"limit\":100000}"),
            new ToolCall("get_month_totals", "{\"account\":\"Northfield Checking\",\"id\":7}"));

    private final ChatEvalSeeder seeder;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final ToolRegistry registry;
    private final McpSwitch mcp;
    private final McpCallLog log;
    private final JdbcTemplate jdbc;
    private final McpTestClient client;
    private final JsonMapper json;

    McpToolResultsTest(ChatEvalSeeder seeder, ToolExecutor executor, OutboundTurnFactory turns, ToolRegistry registry,
                       McpSwitch mcp, McpCallLog log, JdbcTemplate jdbc, MockMvc mvc, JsonMapper json) {
        this.seeder = seeder;
        this.executor = executor;
        this.turns = turns;
        this.registry = registry;
        this.mcp = mcp;
        this.log = log;
        this.jdbc = jdbc;
        this.client = new McpTestClient(mvc, json);
        this.json = json;
    }

    @BeforeEach
    void sampleData() throws Exception {
        jdbc.update("DELETE FROM mcp_call");
        seeder.seed("SAMPLE");
    }

    @AfterEach
    void clear() {
        mcp.disable();
        jdbc.update("DELETE FROM mcp_call");
        seeder.clear();
    }

    @Test
    void anOutsideCallReturnsByteForByteWhatTheToolReturnsToCorgi() throws Exception {
        String token = mcp.enable().token();
        assertThat(CALLS.stream().map(ToolCall::name).distinct().toList())
                .as("every tool is called").containsExactlyInAnyOrderElementsOf(registry.names());

        int ok = 0;
        for (ToolCall call : CALLS) {
            ToolOutcome corgi = executor.execute(call, turns.start());

            JsonNode result = client.call(token, call.name(), call.arguments());

            assertThat(result.get("content")).as(call.toString()).hasSize(1);
            assertThat(result.get("content").get(0).get("type").asString()).isEqualTo("text");
            assertThat(result.get("content").get(0).get("text").asString().getBytes(StandardCharsets.UTF_8))
                    .as("%s %s", call.name(), call.arguments())
                    .isEqualTo(corgi.json().getBytes(StandardCharsets.UTF_8));
            assertThat(result.get("isError").asBoolean()).as(call.toString())
                    .isEqualTo(corgi.status() != ToolStatus.OK);
            assertThat(result.has("structuredContent")).isFalse();
            ok += corgi.status() == ToolStatus.OK ? 1 : 0;
        }
        assertThat(ok).as("calls that returned data").isEqualTo(CALLS.size() - 2);
    }

    @Test
    void whatNeverLeavesThroughCorgiDoesNotLeaveThroughMcp() throws Exception {
        String token = mcp.enable().token();
        StringBuilder all = new StringBuilder();
        for (ToolCall call : CALLS) {
            all.append(client.call(token, call.name(), call.arguments()).get("content").get(0).get("text").asString());
        }

        // Aliases, never the accounts: no name, institution or last four of the sample accounts.
        assertThat(all).contains("CHECKING-1", "CARD-1");
        ChatEvalSeeder.SAMPLE_NAMES.values().forEach(names -> assertThat(all).doesNotContain(names));
        assertThat(all).doesNotContain("\"balance\"", "\"taxNote\"", "\"receipt", "\"accountId\"", "\"txnId\"");
    }

    /**
     * Receipt text (docs/plans/phase-10.md §25 D, §26.4): a receipt on every transaction of the sample, every line
     * of it a canary, and every tool called through both doors, the receipt filters among them. The filters find
     * the transactions; no result holds a word of a receipt, a line, a score or the uploaded file's name, and the
     * call log holds the client's own arguments and nothing found. Rows written by SQL: no file, nothing read.
     */
    @Test
    void aReceiptsTextIsInNoToolResultThroughCorgiOrThroughMcp() throws Exception {
        List<Long> txns = jdbc.queryForList("SELECT id FROM txn", Long.class);
        assertThat(txns).hasSizeGreaterThan(100);
        for (long txn : txns) {
            ReceiptTextFixture.attach(jdbc, txn, List.of("ZZCANARY PLUM JAM 340G", "LINECANARY QUINCE PASTE",
                    "TOTALCANARY 12.34"));
        }
        jdbc.update("UPDATE txn_receipt SET original_name = 'NAMECANARY.jpg'");
        jdbc.update("UPDATE txn_receipt_text SET reader = 'READERCANARY'");
        String token = mcp.enable().token();
        List<ToolCall> calls = new java.util.ArrayList<>(CALLS);
        calls.add(new ToolCall("list_transactions", "{\"receiptWords\":\"plum jam\",\"limit\":25}"));
        calls.add(new ToolCall("list_transactions", "{\"receiptWords\":\"quince\",\"month\":\"2026-06\",\"limit\":3}"));
        calls.add(new ToolCall("list_transactions", "{\"receiptWords\":\"quince past\",\"limit\":2}"));
        calls.add(new ToolCall("list_transactions", "{\"hasReceipt\":true,\"limit\":25}"));
        calls.add(new ToolCall("list_transactions", "{\"hasReceipt\":false,\"limit\":25}"));

        StringBuilder all = new StringBuilder();
        for (ToolCall call : calls) {
            String corgi = executor.execute(call, turns.start()).json();
            String outside = client.call(token, call.name(), call.arguments()).get("content").get(0).get("text")
                    .asString();
            assertThat(outside).as("%s: both doors, byte for byte", call).isEqualTo(corgi);
            all.append(corgi).append(outside);
        }
        JsonNode found = json.readTree(executor.execute(calls.get(calls.size() - 5), turns.start()).json())
                .get("result");
        assertThat(found.get("total").get("count").asInt()).as("the filter did find them: every transaction")
                .isGreaterThan(100);
        assertThat(found.get("truncated").asBoolean()).as("and says more matched than it lists").isTrue();
        assertThat(found.get("items")).hasSize(25);
        JsonNode close = json.readTree(executor.execute(calls.get(calls.size() - 3), turns.start()).json())
                .get("result");
        assertThat(close.get("items")).as("a close spelling finds them too").hasSize(2);

        assertThat(all).doesNotContainIgnoringCase("canary").doesNotContainIgnoringCase("plum")
                .doesNotContainIgnoringCase("quince").doesNotContainIgnoringCase("paste").doesNotContain("340G")
                .doesNotContain("12.34").doesNotContainIgnoringCase("jam")
                .doesNotContain("receiptLine").doesNotContain("\"lines\"").doesNotContain("\"text\"").doesNotContain("score")
                .doesNotContain("similarity").doesNotContain("\"matched").doesNotContain("snippet")
                .doesNotContain("receiptCount").doesNotContain("\"receiptWords\"");
        java.util.regex.Matcher receiptFields = java.util.regex.Pattern.compile("\"[A-Za-z]*[Rr]eceipt[A-Za-z]*\"")
                .matcher(all);
        java.util.Set<String> fields = new java.util.TreeSet<>();
        while (receiptFields.find()) {
            fields.add(receiptFields.group());
        }
        assertThat(fields).as("the one thing a result says of a receipt: whether a row has one")
                .containsExactly("\"hasReceipt\"");
        assertThat(jdbc.queryForObject("SELECT string_agg(arguments, ' ') FROM mcp_call", String.class))
                .doesNotContainIgnoringCase("canary").doesNotContain("340G");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_call WHERE embedding_request", Integer.class))
                .as("only search_transactions embeds; a receipt search asks no model for anything")
                .isEqualTo((int) calls.stream().filter(c -> c.name().equals("search_transactions")).count());
    }

    @Test
    void everyCallIsRecordedWithItsArgumentsSizeAndWhetherItEmbedded() throws Exception {
        String token = mcp.enable().token();
        String search = client.call(token, "search_transactions", "{\"query\":\"coffee\",\"limit\":10}")
                .get("content").get(0).get("text").asString();
        client.call(token, "get_data_coverage", "{}");
        client.call(token, "list_transactions", "{\"limit\":100000}");

        List<McpCall> calls = log.latest(10).reversed();

        assertThat(calls).extracting(McpCall::tool)
                .containsExactly("search_transactions", "get_data_coverage", "list_transactions");
        assertThat(calls).extracting(McpCall::status).containsExactly("OK", "OK", "INVALID_ARGUMENTS");
        assertThat(calls).extracting(McpCall::embeddingRequest).containsExactly(true, false, false);
        assertThat(calls).extracting(McpCall::clientName).containsOnly(McpTestClient.USER_AGENT);
        assertThat(calls.get(0).arguments()).isEqualTo("{\"query\":\"coffee\",\"limit\":10}");
        assertThat(calls.get(0).resultBytes()).isEqualTo(search.getBytes(StandardCharsets.UTF_8).length);
        assertThat(calls.get(2).arguments()).isEqualTo("{\"limit\":100000}");
        assertThat(calls).allSatisfy(call -> assertThat(call.argumentsCut()).isFalse());
    }
}
