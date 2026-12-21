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
     * Receipt text (docs/plans/phase-10.md §25, D): a receipt and its text on every transaction of the sample, and
     * no tool returns a word of it, to Corgi or to an outside client. The rows are written here by SQL (the vault is
     * off in this test, so no file is involved): what is proved is that no tool reads those tables.
     */
    @Test
    void aReceiptsTextIsInNoToolResultThroughCorgiOrThroughMcp() throws Exception {
        String canary = "RECEIPT-TEXT-CANARY OAT MILK 4.29";
        jdbc.update("""
                INSERT INTO txn_receipt (txn_id, stored_name, original_name, kind, size_bytes, sha256)
                SELECT id, md5(id::text) || '.jpg', 'RECEIPT-NAME-CANARY.jpg', 'JPEG', 1, repeat('0', 64) FROM txn""");
        int texts = jdbc.update("""
                INSERT INTO txn_receipt_text (receipt_id, state, text, reader, read_at)
                SELECT id, 'READ', ?, 'RECEIPT-READER-CANARY', now() FROM txn_receipt""", canary);
        assertThat(texts).as("every sample transaction has a read receipt").isGreaterThan(100);
        String token = mcp.enable().token();

        StringBuilder all = new StringBuilder();
        for (ToolCall call : CALLS) {
            all.append(executor.execute(call, turns.start()).json());
            all.append(client.call(token, call.name(), call.arguments()).get("content").get(0).get("text").asString());
        }

        assertThat(all).doesNotContain("CANARY").doesNotContain("OAT MILK").doesNotContainIgnoringCase("receipt");
        assertThat(jdbc.queryForObject("SELECT string_agg(arguments, ' ') FROM mcp_call", String.class))
                .doesNotContain("CANARY");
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
