package com.finalysis.chat.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.ToolName;
import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.mcp.McpCallLog;
import com.finalysis.mcp.McpSwitch;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.McpTestClient;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What an outside client sees when it lists the tools (docs/plans/phase-10.md §23.4): the 13 of {@link ToolRegistry},
 * each with the name, description and input schema chat sends, and nothing else. A name that is not one of them runs
 * nothing, whatever it is called.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
class McpToolListTest {

    private final ToolRegistry registry;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final McpSwitch mcp;
    private final McpCallLog log;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final McpTestClient client;
    private String token;

    McpToolListTest(ToolRegistry registry, ToolExecutor executor, OutboundTurnFactory turns, McpSwitch mcp,
                    McpCallLog log, JdbcTemplate jdbc, MockMvc mvc, JsonMapper json) {
        this.registry = registry;
        this.executor = executor;
        this.turns = turns;
        this.mcp = mcp;
        this.log = log;
        this.jdbc = jdbc;
        this.json = json;
        this.client = new McpTestClient(mvc, json);
    }

    @BeforeEach
    void on() {
        jdbc.update("DELETE FROM mcp_call");
        token = mcp.enable().token();
    }

    @AfterEach
    void off() {
        mcp.disable();
        jdbc.update("DELETE FROM mcp_call");
    }

    @Test
    void theListIsCorgisThirteenToolsWithTheirOwnDefinitions() throws Exception {
        JsonNode tools = client.ok(token, McpTestClient.rpc("tools/list", "{}")).get("result").get("tools");

        List<ToolRegistry.Definition> definitions = registry.definitions();
        assertThat(definitions).hasSize(13);
        assertThat(tools).hasSize(13);
        List<String> listed = new ArrayList<>();
        for (JsonNode tool : tools) {
            String name = tool.get("name").asString();
            listed.add(name);
            ToolRegistry.Definition definition = definitions.stream().filter(d -> d.name().equals(name)).findFirst()
                    .orElseThrow(() -> new AssertionError(name + " is not one of chat's tools"));
            assertThat(tool.get("description").asString()).as(name).isEqualTo(definition.description());
            assertThat(tool.get("inputSchema")).as(name).isEqualTo(json.readTree(definition.inputSchema()));
            assertThat(tool.get("inputSchema").get("additionalProperties").asBoolean()).as(name).isFalse();
        }
        assertThat(listed).containsExactlyInAnyOrderElementsOf(
                Arrays.stream(ToolName.values()).map(ToolName::wire).toList());
        assertThat(client.ok(token, McpTestClient.rpc("tools/list", "{}")).get("result").has("nextCursor")).isFalse();
    }

    /**
     * Part 2 (docs/plans/phase-10.md §24.2): each listed tool says it is read-only, in the protocol's annotation, and
     * that is all the list adds to chat's definition. The registry's definitions have no such field and are what they
     * were, so what Corgi's model is sent did not move.
     */
    @Test
    void everyToolCarriesTheReadOnlyAnnotationAndNothingElseIsAdded() throws Exception {
        JsonNode tools = client.ok(token, McpTestClient.rpc("tools/list", "{}")).get("result").get("tools");

        assertThat(tools).hasSize(13);
        for (JsonNode tool : tools) {
            String name = tool.get("name").asString();
            assertThat(tool.propertyNames()).as(name)
                    .containsExactlyInAnyOrder("name", "description", "inputSchema", "annotations");
            assertThat(tool.get("annotations").propertyNames()).as(name).containsExactly("readOnlyHint");
            assertThat(tool.get("annotations").get("readOnlyHint").isBoolean()).as(name).isTrue();
            assertThat(tool.get("annotations").get("readOnlyHint").asBoolean()).as(name).isTrue();
        }
        assertThat(McpToolServer.READ_ONLY.destructiveHint()).isNull();
        assertThat(McpToolServer.READ_ONLY.title()).isNull();
        assertThat(Arrays.stream(ToolRegistry.Definition.class.getRecordComponents()).map(c -> c.getName()))
                .as("chat's definition has no annotation: the marker is the bridge's alone")
                .noneMatch(component -> component.toLowerCase().contains("annotation")
                        || component.toLowerCase().contains("readonly"));
    }

    @Test
    void theServerOffersToolsAndNothingElse() throws Exception {
        JsonNode result = client.ok(token, McpTestClient.rpc("initialize", """
                {"protocolVersion":"2025-06-18","capabilities":{},
                 "clientInfo":{"name":"test-mcp-client","version":"1.0"}}""")).get("result");

        assertThat(result.get("serverInfo").get("name").asString()).isEqualTo(McpToolServer.SERVER_NAME);
        assertThat(result.get("capabilities").has("tools")).isTrue();
        assertThat(result.get("capabilities").has("resources")).isFalse();
        assertThat(result.get("capabilities").has("prompts")).isFalse();
        assertThat(result.has("instructions")).isFalse();
        assertThat(client.ok(token, McpTestClient.rpc("ping", "{}")).has("result")).isTrue();
        assertThat(client.send(token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").getStatus())
                .isEqualTo(202);
    }

    /** A method the server doesn't have is an error of the protocol, without the transport's stack trace. */
    @Test
    void aMethodTheServerDoesNotHaveIsAFixedError() throws Exception {
        for (String method : List.of("resources/list", "prompts/list", "resources/templates/list",
                "completion/complete", "no/such/method")) {
            var response = client.send(token, McpTestClient.rpc(method, "{}"));
            String body = response.getContentAsString();

            assertThat(response.getStatus()).as(method).isIn(200, 500);
            JsonNode node = json.readTree(body);
            assertThat(node.has("error")).as("%s answered %s", method, body).isTrue();
            assertThat(node.has("result")).as(method).isFalse();
            assertThat(body).as(method).doesNotContain("stackTrace", "className", "com.finalysis",
                    "io.modelcontextprotocol");
        }
        assertThat(log.latest(10)).isEmpty();
    }

    /** "Every call is recorded" holds the other way round too: a result that can't be recorded is not returned. */
    @Test
    void aCallThatCannotBeRecordedReturnsNothing() {
        McpCallLog broken = new McpCallLog(null, null) {
            @Override
            public void record(String clientName, String tool, String arguments, String status, int resultBytes,
                               boolean embeddingRequest) {
                throw new IllegalStateException("insert failed for " + arguments);
            }
        };
        McpToolCalls calls = new McpToolCalls(executor, turns, broken, json);

        assertThatThrownBy(() -> calls.call("get_data_coverage", Map.of("secret", "do not repeat me"), "client"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The call could not be completed.")
                .hasNoCause();
    }

    @Test
    void aNameThatIsNotOneOfCorgisToolsRunsNothing() throws Exception {
        for (String name : List.of("delete_transaction", "set_category", "run_sql", "get_balances", "get_receipts",
                "GET_MONTH_TOTALS", "get_month_totals ", "")) {
            var response = client.send(token, McpTestClient.toolCall(name, "{}"));
            String body = response.getContentAsString();

            JsonNode node = response.getStatus() == 200 && !body.isBlank() ? json.readTree(body) : null;
            boolean refused = node == null || node.has("error")
                    || (node.has("result") && node.get("result").path("isError").asBoolean(false));
            assertThat(refused).as("'%s' answered %s %s", name, response.getStatus(), body).isTrue();
            assertThat(body).as(name).doesNotContain("\"months\"").doesNotContain("\"rows\"");
        }
        assertThat(log.latest(10)).as("nothing ran, so nothing was recorded").isEmpty();
    }
}
