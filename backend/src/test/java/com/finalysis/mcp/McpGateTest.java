package com.finalysis.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.finalysis.support.IntegrationTest;
import com.finalysis.support.McpTestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The door of {@code /mcp} (docs/plans/phase-10.md §23.2, §23.4): off by default; then this computer only, no web
 * page, and a token. Each refusal has its own code, says nothing about the data, and runs no tool (nothing reaches
 * the call log). The locked vault is {@code McpVaultGateTest}'s.
 */
@IntegrationTest
@AutoConfigureMockMvc
class McpGateTest {

    private static final String CALL = McpTestClient.toolCall("get_data_coverage", "{}");
    private static final String LIST = McpTestClient.rpc("tools/list", "{}");

    private final MockMvc mvc;
    private final JsonMapper json;
    private final McpSwitch mcp;
    private final JdbcTemplate jdbc;
    private final McpTestClient client;

    McpGateTest(MockMvc mvc, JsonMapper json, McpSwitch mcp, JdbcTemplate jdbc) {
        this.mvc = mvc;
        this.json = json;
        this.mcp = mcp;
        this.jdbc = jdbc;
        this.client = new McpTestClient(mvc, json);
    }

    @BeforeEach
    @AfterEach
    void off() {
        mcp.disable();
        jdbc.update("DELETE FROM app_setting WHERE key LIKE 'mcp.%'");
        jdbc.update("DELETE FROM mcp_call");
    }

    @Test
    void offByDefault() throws Exception {
        assertThat(mcp.status().enabled()).isFalse();

        refused(mvc.perform(McpTestClient.request(null, CALL)).andReturn().getResponse(), 404, "mcp-off");
        refused(client.send("any-token", LIST), 404, "mcp-off");
        refused(mvc.perform(get("/mcp")).andReturn().getResponse(), 404, "mcp-off");
        nothingRan();
    }

    @Test
    void turnedOffAgainItAnswersNoOne() throws Exception {
        String token = mcp.enable().token();
        assertThat(client.ok(token, LIST).get("result").get("tools")).hasSize(13);

        mcp.disable();

        refused(client.send(token, CALL), 404, "mcp-off");
        nothingRan();
    }

    @Test
    void aMissingOrWrongTokenIsRefused() throws Exception {
        String token = mcp.enable().token();

        MockHttpServletResponse none = client.send(null, CALL);
        refused(none, 401, "token-refused");
        assertThat(none.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        refused(client.send("not-the-token", CALL), 401, "token-refused");
        refused(client.send(token + "x", CALL), 401, "token-refused");
        refused(client.send(token.substring(1), CALL), 401, "token-refused");
        refused(client.send("", CALL), 401, "token-refused");
        refused(mvc.perform(McpTestClient.request(null, CALL).header("Authorization", "Basic " + token)).andReturn()
                .getResponse(), 401, "token-refused");
        refused(mvc.perform(McpTestClient.request(null, CALL).queryParam("token", token)).andReturn().getResponse(),
                401, "token-refused");
        nothingRan();
    }

    @Test
    void aNewTokenEndsTheOldOne() throws Exception {
        String first = mcp.enable().token();
        String second = mcp.enable().token();

        assertThat(second).isNotEqualTo(first);
        refused(client.send(first, CALL), 401, "token-refused");
        assertThat(client.ok(second, LIST).has("result")).isTrue();
    }

    @Test
    void aRequestWithAnOriginIsRefusedEvenTheAppsOwn() throws Exception {
        String token = mcp.enable().token();

        // The app's own page may call the API, but is no MCP client.
        refused(mvc.perform(McpTestClient.request(token, CALL).header("Origin", "http://localhost:5173")).andReturn()
                .getResponse(), 403, "origin-refused");
        refused(mvc.perform(McpTestClient.request(token, CALL).header("Origin", "null")).andReturn().getResponse(),
                403, "origin-refused");
        // Another site's page is stopped earlier, by the Host and Origin filter.
        refused(mvc.perform(McpTestClient.request(token, CALL).header("Origin", "https://evil.example")).andReturn()
                .getResponse(), 403, "origin-refused");
        nothingRan();
    }

    @Test
    void aRequestThatIsNotFromThisComputerIsRefused() throws Exception {
        String token = mcp.enable().token();

        refused(perform(McpTestClient.request(token, CALL), "192.168.1.20", "127.0.0.1", false), 403, "local-only");
        refused(perform(McpTestClient.request(token, CALL), "127.0.0.1", "192.168.1.5", false), 403, "local-only");
        refused(perform(McpTestClient.request(token, CALL), "fe80::1", "::1", false), 403, "local-only");
        refused(perform(McpTestClient.request(token, CALL), "not an address", "127.0.0.1", false), 403, "local-only");
        // The phone listener is HTTPS: a logged-in phone is not a client either.
        refused(perform(McpTestClient.request(token, CALL), "127.0.0.1", "127.0.0.1", true), 403, "local-only");
        // A header can't make a request local.
        refused(perform(McpTestClient.request(token, CALL).header("X-Forwarded-For", "127.0.0.1"), "10.0.0.8",
                "127.0.0.1", false), 403, "local-only");
        nothingRan();

        assertThat(perform(McpTestClient.request(token, LIST), "::1", "::1", false).getStatus()).isEqualTo(200);
    }

    @Test
    void aHostThatIsNotThisComputerIsRefused() throws Exception {
        String token = mcp.enable().token();

        MockHttpServletResponse response = mvc.perform(McpTestClient.request(token, CALL)
                .with(request -> {
                    request.setServerName("rebound.example");
                    return request;
                })).andReturn().getResponse();

        refused(response, 421, "host-refused");
        nothingRan();
    }

    /** The specification's answer of a server with no event stream and no session: 405, and the client carries on. */
    @Test
    void getAndDeleteAnswer405AndPostStillWorks() throws Exception {
        String token = mcp.enable().token();

        for (MockHttpServletRequestBuilder probe : new MockHttpServletRequestBuilder[] {
                get("/mcp").accept("text/event-stream"), delete("/mcp").header("Mcp-Session-Id", "abc")}) {
            MockHttpServletResponse response = mvc.perform(probe.header("Authorization", "Bearer " + token))
                    .andReturn().getResponse();
            refused(response, 405, "method-not-allowed");
            assertThat(response.getHeader("Allow")).isEqualTo("POST");
            assertThat(response.getContentType()).doesNotContain("text/event-stream");
        }
        // A probe without the token learns nothing about the methods.
        refused(mvc.perform(get("/mcp").accept("text/event-stream")).andReturn().getResponse(), 401, "token-refused");

        MockHttpServletResponse post = client.send(token, LIST);
        assertThat(post.getStatus()).isEqualTo(200);
        assertThat(post.getHeader("Mcp-Session-Id")).as("stateless: no session is given").isNull();
        assertThat(json.readTree(post.getContentAsString()).get("result").get("tools")).hasSize(13);
    }

    @Test
    void aCallThroughTheOpenDoorRunsAndIsRecorded() throws Exception {
        String token = mcp.enable().token();

        JsonNode result = client.call(token, "get_data_coverage", "{}");

        assertThat(result.get("isError").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_call WHERE tool = 'get_data_coverage'",
                Integer.class)).isEqualTo(1);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder builder, String remote, String local,
                                            boolean secure) throws Exception {
        return mvc.perform(builder.secure(secure).with(request -> {
            request.setRemoteAddr(remote);
            request.setLocalAddr(local);
            return request;
        })).andReturn().getResponse();
    }

    private void refused(MockHttpServletResponse response, int status, String code) throws Exception {
        String body = response.getContentAsString();
        assertThat(response.getStatus()).as(body).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(json.readTree(body).get("type").asString()).isEqualTo("urn:finalysis:problem:" + code);
        assertThat(body).doesNotContain("jsonrpc").doesNotContain("tools");
    }

    private void nothingRan() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_call", Integer.class)).isZero();
    }
}
