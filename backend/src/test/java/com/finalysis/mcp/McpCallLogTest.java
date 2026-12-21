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
        McpRetention retention = new McpRetention(log, new McpRefusalLog(jdbcClient, Clock.fixed(NOW, ZoneOffset.UTC)),
                90, Clock.fixed(NOW, ZoneOffset.UTC));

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
        assertThat(McpRetention.class.getConstructors()[0].getParameters()[2]
                .getAnnotation(org.springframework.beans.factory.annotation.Value.class).value())
                .isEqualTo("${finalysis.chat.retention-days:90}");
    }

    // ------------------------------------------------------------------ part 2: the log screen (plan §24.2)

    private JsonNode read(String url, String... params) throws Exception {
        var request = get(url);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        return json.readTree(response.getContentAsString());
    }

    private void sevenCalls() {
        for (int i = 0; i < 4; i++) {
            logAt(NOW.plusSeconds(i)).record("alpha/1.0", i < 3 ? "get_trends" : "get_alerts", "{}", "OK", 10, false);
        }
        logAt(NOW.plusSeconds(10)).record("beta/2", "get_trends", "{}", "OK", 10, false);
        logAt(NOW.plusSeconds(11)).record(null, "search_transactions", "{}", "OK", 10, true);
        logAt(NOW.plusSeconds(12)).record("beta/2", "get_alerts", "{}", "REFUSED", 10, false);
    }

    @Test
    void theLogIsPagedNewestFirst() throws Exception {
        sevenCalls();

        JsonNode first = read("/api/mcp/calls", "size", "3");
        JsonNode third = read("/api/mcp/calls", "size", "3", "page", "3");
        JsonNode past = read("/api/mcp/calls", "size", "3", "page", "40");

        assertThat(first.get("total").asLong()).isEqualTo(7);
        assertThat(first.get("page").asInt()).isEqualTo(1);
        assertThat(first.get("pages").asInt()).isEqualTo(3);
        assertThat(first.get("previousPage").isNull()).isTrue();
        assertThat(first.get("nextPage").asInt()).isEqualTo(2);
        assertThat(first.get("calls")).hasSize(3);
        assertThat(first.get("calls").get(0).get("status").asString()).isEqualTo("REFUSED");
        assertThat(third.get("calls")).hasSize(1);
        assertThat(third.get("previousPage").asInt()).isEqualTo(2);
        assertThat(third.get("nextPage").isNull()).isTrue();
        assertThat(past.get("page").asInt()).as("a page past the end is the last").isEqualTo(3);
        assertThat(read("/api/mcp/calls", "size", "100000").get("size").asInt()).isEqualTo(200);
        assertThat(read("/api/mcp/calls", "page", "-4").get("page").asInt()).isEqualTo(1);
    }

    @Test
    void theLogIsFilteredByClientAndByTool() throws Exception {
        sevenCalls();

        assertThat(read("/api/mcp/calls", "client", "alpha/1.0").get("total").asLong()).isEqualTo(4);
        assertThat(read("/api/mcp/calls", "client", "beta/2", "tool", "get_trends").get("total").asLong())
                .isEqualTo(1);
        assertThat(read("/api/mcp/calls", "tool", "get_alerts").get("total").asLong()).isEqualTo(2);
        assertThat(read("/api/mcp/calls", "client", "alpha").get("total").asLong()).as("the exact name").isZero();
        JsonNode unnamed = read("/api/mcp/calls", "unnamed", "true");
        assertThat(unnamed.get("total").asLong()).isEqualTo(1);
        assertThat(unnamed.get("calls").get(0).get("clientName").isNull()).isTrue();
        assertThat(unnamed.get("calls").get(0).get("embeddingRequest").asBoolean()).isTrue();
        // A filter is a value, never SQL.
        assertThat(read("/api/mcp/calls", "client", "x' OR '1'='1").get("total").asLong()).isZero();
        assertThat(read("/api/mcp/calls", "tool", "get_trends; DROP TABLE mcp_call").get("total").asLong()).isZero();
        assertThat(read("/api/mcp/calls").get("total").asLong()).isEqualTo(7);
        JsonNode empty = read("/api/mcp/calls", "tool", "get_goals");
        assertThat(empty.get("pages").asInt()).as("an empty list is one empty page").isEqualTo(1);
        assertThat(empty.get("calls")).isEmpty();
    }

    @Test
    void theSummaryCountsTodayAndTheLastThirtyDaysPerClient() throws Exception {
        Instant noon = NOW.plus(Duration.ofHours(2));
        logAt(noon.minus(Duration.ofMinutes(5))).record("alpha/1.0", "get_trends", "{}", "OK", 10, false);
        logAt(noon.minus(Duration.ofHours(11))).record("alpha/1.0", "get_trends", "{}", "OK", 10, false);
        logAt(noon.minus(Duration.ofHours(13))).record("alpha/1.0", "get_alerts", "{}", "OK", 10, false);
        logAt(noon.minus(Duration.ofDays(29))).record("beta/2", "get_trends", "{}", "OK", 10, false);
        logAt(noon.minus(Duration.ofDays(31))).record("beta/2", "get_trends", "{}", "OK", 10, false);
        logAt(noon.minus(Duration.ofDays(40))).record(null, "get_goals", "{}", "OK", 10, false);

        McpCallLog.Summary summary = logAt(noon).summary();

        assertThat(summary.callsToday()).as("since midnight, not the last 24 hours").isEqualTo(2);
        assertThat(summary.callsLast30Days()).isEqualTo(4);
        assertThat(summary.clients()).containsExactly(
                new McpCallLog.ClientCalls("alpha/1.0", 2, 3),
                new McpCallLog.ClientCalls("beta/2", 0, 1),
                new McpCallLog.ClientCalls(null, 0, 0));
        assertThat(summary.tools()).containsExactly("get_alerts", "get_goals", "get_trends");
        assertThat(summary.lastCallAt().toInstant()).isEqualTo(noon.minus(Duration.ofMinutes(5)));

        JsonNode api = read("/api/mcp/calls/summary");
        assertThat(api.get("clientNameIs").asString()).isEqualTo("SELF_REPORTED");
        assertThat(api.get("day").asString()).matches("\\d{4}-\\d{2}-\\d{2}");
        assertThat(api.get("clients")).hasSize(3);
        assertThat(api.get("tools")).hasSize(3);
    }

    @Test
    void anEmptyLogHasNoLastCall() throws Exception {
        assertThat(logAt(NOW).lastCallAt()).isNull();
        assertThat(logAt(NOW).summary().clients()).isEmpty();
        assertThat(read("/api/mcp/status").get("lastCallAt").isNull()).isTrue();

        logAt(NOW).record("alpha/1.0", "get_trends", "{}", "OK", 10, false);
        assertThat(java.time.OffsetDateTime.parse(read("/api/mcp/status").get("lastCallAt").asString()).toInstant())
                .isEqualTo(NOW);
    }

    @Test
    void clearLogDeletesEveryCallAndLeavesTheRefusedRequests() throws Exception {
        sevenCalls();
        jdbc.update("DELETE FROM mcp_refusal");
        jdbc.update("INSERT INTO mcp_refusal (refused_at, reason) VALUES (now(), 'OFF')");
        try {
            assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .delete("/api/mcp/calls")).andReturn().getResponse().getStatus()).isEqualTo(204);

            assertThat(read("/api/mcp/calls").get("total").asLong()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_refusal", Integer.class)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM mcp_refusal");
        }
    }
}
