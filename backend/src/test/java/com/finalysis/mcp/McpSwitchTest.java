package com.finalysis.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.finalysis.support.IntegrationTest;
import com.finalysis.support.McpTestClient;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The switch and its token (docs/plans/phase-10.md §23.2, §23.3 decision 4): the stored setting turns the server on,
 * {@code POST /api/mcp/enable} is the one response with the token, only its hash is kept, and
 * {@code finalysis.mcp.allowed=false} forbids the server whatever is stored. The API is this computer's only.
 */
@IntegrationTest
@AutoConfigureMockMvc
class McpSwitchTest {

    private final MockMvc mvc;
    private final JsonMapper json;
    private final McpSwitch mcp;
    private final JdbcTemplate jdbc;
    private final JdbcClient jdbcClient;
    private final McpTestClient client;

    McpSwitchTest(MockMvc mvc, JsonMapper json, McpSwitch mcp, JdbcTemplate jdbc, JdbcClient jdbcClient) {
        this.mvc = mvc;
        this.json = json;
        this.mcp = mcp;
        this.jdbc = jdbc;
        this.jdbcClient = jdbcClient;
        this.client = new McpTestClient(mvc, json);
    }

    @BeforeEach
    @AfterEach
    void off() {
        jdbc.update("DELETE FROM app_setting WHERE key LIKE 'mcp.%'");
        jdbc.update("DELETE FROM mcp_call");
    }

    @Test
    void theTokenIsShownOnceAndOnlyItsHashIsStored() throws Exception {
        JsonNode status = body(mvc.perform(get("/api/mcp/status")).andReturn().getResponse(), 200);
        assertThat(status.get("enabled").asBoolean()).isFalse();
        assertThat(status.get("allowed").asBoolean()).isTrue();
        assertThat(status.has("token")).isFalse();

        MockHttpServletResponse response = mvc.perform(post("/api/mcp/enable")).andReturn().getResponse();
        JsonNode enabled = body(response, 200);
        String token = enabled.get("token").asString();

        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(enabled.get("endpoint").asString()).isEqualTo("/mcp");
        List<String> stored = jdbc.queryForList("SELECT value FROM app_setting", String.class);
        assertThat(stored).noneMatch(value -> value.contains(token));
        assertThat(jdbc.queryForObject("SELECT value FROM app_setting WHERE key = 'mcp.token-sha256'", String.class))
                .matches("[0-9a-f]{64}");

        String later = mvc.perform(get("/api/mcp/status")).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(later).get("enabled").asBoolean()).isTrue();
        assertThat(json.readTree(later).get("enabledAt").asString()).isNotBlank();
        assertThat(later).doesNotContain(token).doesNotContain("token");
        assertThat(mvc.perform(get("/api/mcp/calls")).andReturn().getResponse().getContentAsString())
                .doesNotContain(token);
        assertThat(enabled.get("address").asString()).matches("http://127\\.0\\.0\\.1:\\d+/mcp")
                .isEqualTo(json.readTree(later).get("address").asString());
        assertThat(client.ok(token, McpTestClient.rpc("tools/list", "{}")).has("result")).isTrue();
    }

    /**
     * Part 2 (docs/plans/phase-10.md §24.3): after the token was shown, no read of the API returns it, its hash or
     * anything named for it, whatever was called and refused in between; and the address never carries it.
     */
    @Test
    void noReadReturnsTheTokenAfterItWasShown() throws Exception {
        String token = body(mvc.perform(post("/api/mcp/enable")).andReturn().getResponse(), 200).get("token")
                .asString();
        client.call(token, "get_data_coverage", "{}");
        client.send(token + "x", McpTestClient.rpc("tools/list", "{}"));
        mvc.perform(McpTestClient.request(token, McpTestClient.rpc("tools/list", "{}")).queryParam("token", token))
                .andReturn();
        String hash = jdbc.queryForObject("SELECT value FROM app_setting WHERE key = 'mcp.token-sha256'",
                String.class);
        try {
            for (String read : List.of("/api/mcp/status", "/api/mcp/calls", "/api/mcp/calls/summary",
                    "/api/mcp/refusals", "/api/status")) {
                MockHttpServletResponse response = mvc.perform(get(read)).andReturn().getResponse();
                String text = response.getContentAsString();

                assertThat(response.getStatus()).as(read).isEqualTo(200);
                // The one place the word may stand is a refusal's reason, which names what was wrong, not the token.
                assertThat(text.replace("WRONG_TOKEN", "")).as(read).doesNotContain(token).doesNotContain(hash)
                        .doesNotContainIgnoringCase("token");
                assertThat(text).as(read).doesNotContain(token.substring(0, 12)).doesNotContain(hash.substring(0, 16));
            }
            assertThat(json.readTree(mvc.perform(get("/api/mcp/status")).andReturn().getResponse()
                    .getContentAsString()).get("address").asString()).doesNotContain("?").doesNotContain(token);
            // Turning it off returns the status, not the token it forgot.
            assertThat(mvc.perform(post("/api/mcp/disable")).andReturn().getResponse().getContentAsString())
                    .doesNotContain(token).doesNotContain(hash).doesNotContainIgnoringCase("token");
        } finally {
            jdbc.update("DELETE FROM mcp_refusal");
        }
    }

    /** "New token" is the same request as turning it on: a new one each time, and the old one ends at once. */
    @Test
    void aNewTokenIsShownOnceToo() throws Exception {
        String first = body(mvc.perform(post("/api/mcp/enable")).andReturn().getResponse(), 200).get("token")
                .asString();
        JsonNode again = body(mvc.perform(post("/api/mcp/enable")).andReturn().getResponse(), 200);
        String second = again.get("token").asString();

        assertThat(second).isNotEqualTo(first).matches("[A-Za-z0-9_-]{43}");
        assertThat(client.send(first, McpTestClient.rpc("tools/list", "{}")).getStatus()).isEqualTo(401);
        assertThat(client.ok(second, McpTestClient.rpc("tools/list", "{}")).has("result")).isTrue();
        assertThat(mvc.perform(get("/api/mcp/status")).andReturn().getResponse().getContentAsString())
                .doesNotContain(first).doesNotContain(second);
        jdbc.update("DELETE FROM mcp_refusal");
    }

    @Test
    void disableTurnsItOffAndForgetsTheToken() throws Exception {
        String token = body(mvc.perform(post("/api/mcp/enable")).andReturn().getResponse(), 200).get("token")
                .asString();

        JsonNode off = body(mvc.perform(post("/api/mcp/disable")).andReturn().getResponse(), 200);

        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(off.get("enabledAt").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_setting WHERE key = 'mcp.token-sha256'",
                Integer.class)).isZero();
        assertThat(client.send(token, McpTestClient.rpc("tools/list", "{}")).getStatus()).isEqualTo(404);
    }

    @Test
    void thePropertyForbidsItWhateverIsStored() {
        String token = mcp.enable().token();
        McpSwitch forbidden = new McpSwitch(jdbcClient, new McpProperties(false), Clock.systemDefaultZone());

        assertThat(forbidden.status().allowed()).isFalse();
        assertThat(forbidden.status().enabled()).isFalse();
        assertThat(forbidden.door(token)).isEqualTo(McpSwitch.Door.OFF);
        assertThatThrownBy(forbidden::enable).isInstanceOf(McpException.class)
                .extracting(e -> ((McpException) e).code()).isEqualTo("mcp-not-allowed");
        assertThat(mcp.door(token)).as("the refused enable changed nothing").isEqualTo(McpSwitch.Door.OPEN);
    }

    @Test
    void thePropertyNeverTurnsItOn() {
        assertThat(new McpProperties(true).allowed()).isTrue();
        assertThat(mcp.status().allowed()).isTrue();
        assertThat(mcp.status().enabled()).isFalse();
        assertThat(mcp.door("anything")).isEqualTo(McpSwitch.Door.OFF);
    }

    @Test
    void theSettingsApiIsThisComputersOnly() throws Exception {
        for (var request : List.of(post("/api/mcp/enable"), post("/api/mcp/disable"), get("/api/mcp/status"),
                get("/api/mcp/calls"))) {
            MockHttpServletResponse response = mvc.perform(request.with(r -> {
                r.setRemoteAddr("192.168.1.20");
                return r;
            })).andReturn().getResponse();

            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString()).contains("urn:finalysis:problem:local-only")
                    .doesNotContain("token\"");
        }
        assertThat(mcp.status().enabled()).isFalse();
    }

    private JsonNode body(MockHttpServletResponse response, int status) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return json.readTree(response.getContentAsString());
    }
}
