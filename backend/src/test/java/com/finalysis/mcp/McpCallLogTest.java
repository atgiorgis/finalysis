package com.finalysis.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.finalysis.support.IntegrationTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The call log (docs/plans/phase-10.md §23.2, §23.3 decisions 3 and 5): arguments and the client's name are stored
 * capped, the name is labelled as the client's own word, and a call lives as long as chat history
 * ({@code finalysis.chat.retention-days}).
 */
@IntegrationTest
@AutoConfigureMockMvc
class McpCallLogTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

    private final MockMvc mvc;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;
    private final JdbcClient jdbcClient;

    McpCallLogTest(MockMvc mvc, JsonMapper json, JdbcTemplate jdbc, JdbcClient jdbcClient) {
        this.mvc = mvc;
        this.json = json;
        this.jdbc = jdbc;
        this.jdbcClient = jdbcClient;
    }

    @BeforeEach
    @AfterEach
    void empty() {
        jdbc.update("DELETE FROM mcp_call");
    }

    private McpCallLog logAt(Instant time) {
        return new McpCallLog(jdbcClient, Clock.fixed(time, ZoneOffset.UTC));
    }

    @Test
    void argumentsAndTheClientNameAreCapped() {
        String longArguments = "{\"query\":\"" + "x".repeat(5000) + "\"}";
        logAt(NOW).record("a".repeat(250), "search_transactions", longArguments, "REFUSED", 120, false);
        logAt(NOW.plusSeconds(1)).record("  ", "get_trends", "{}", "OK", 2048, false);
        logAt(NOW.plusSeconds(2)).record(null, "get_alerts", "{\"note\":\"a\u0000b\"}", "OK", 10, true);

        List<McpCall> calls = logAt(NOW).latest(10);

        assertThat(calls).extracting(McpCall::tool).containsExactly("get_alerts", "get_trends", "search_transactions");
        McpCall cut = calls.get(2);
        assertThat(cut.arguments()).hasSize(McpCallLog.MAX_ARGUMENT_CHARS).startsWith("{\"query\":\"xxx");
        assertThat(cut.argumentsCut()).isTrue();
        assertThat(cut.clientName()).hasSize(100);
        assertThat(cut.resultBytes()).isEqualTo(120);
        assertThat(calls.get(1).clientName()).isNull();
        assertThat(calls.get(1).argumentsCut()).isFalse();
        assertThat(calls.get(0).clientName()).isNull();
        assertThat(calls.get(0).arguments()).isEqualTo("{\"note\":\"ab\"}");
        assertThat(calls.get(0).embeddingRequest()).isTrue();
    }

    @Test
    void theApiLabelsTheClientNameAsSelfReported() throws Exception {
        logAt(NOW).record("some-client/2.1", "get_trends", "{\"month\":\"2026-08\"}", "OK", 512, false);

        JsonNode body = json.readTree(mvc.perform(get("/api/mcp/calls")).andReturn().getResponse()
                .getContentAsString());

        assertThat(body.get("clientNameIs").asString()).isEqualTo("SELF_REPORTED");
        JsonNode call = body.get("calls").get(0);
        assertThat(call.get("clientName").asString()).isEqualTo("some-client/2.1");
        assertThat(call.get("tool").asString()).isEqualTo("get_trends");
        assertThat(call.get("arguments").asString()).isEqualTo("{\"month\":\"2026-08\"}");
        assertThat(call.get("resultBytes").asInt()).isEqualTo(512);
        assertThat(call.get("status").asString()).isEqualTo("OK");
        assertThat(call.get("embeddingRequest").asBoolean()).isFalse();
        assertThat(call.get("calledAt").asString()).startsWith("2026-12-21");
    }

    @Test
    void aCallIsKeptAsLongAsChatHistory() {
        logAt(NOW.minus(Duration.ofDays(91))).record("old", "get_trends", "{}", "OK", 1, false);
        logAt(NOW.minus(Duration.ofDays(89))).record("recent", "get_trends", "{}", "OK", 1, false);
        McpCallLog log = logAt(NOW);
        McpRetention retention = new McpRetention(log, 90, Clock.fixed(NOW, ZoneOffset.UTC));

        retention.nightly();
        assertThat(log.latest(10)).as("nothing is purged before the database opens").hasSize(2);

        retention.atStartup();
        assertThat(log.latest(10)).extracting(McpCall::clientName).containsExactly("recent");

        retention.onLocking();
        logAt(NOW.minus(Duration.ofDays(200))).record("older", "get_trends", "{}", "OK", 1, false);
        retention.nightly();
        assertThat(log.latest(10)).hasSize(2);
    }

    /** The default is chat's: the same property, so one setting moves both. */
    @Test
    void theRetentionIsChatsProperty() throws Exception {
        assertThat(McpRetention.class.getConstructors()[0].getParameters()[1]
                .getAnnotation(org.springframework.beans.factory.annotation.Value.class).value())
                .isEqualTo("${finalysis.chat.retention-days:90}");
    }
}
