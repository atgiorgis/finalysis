package com.finalysis.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.finalysis.config.RefusedRequest;
import com.finalysis.mcp.McpRefusalLog.Reason;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.McpTestClient;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The refused requests (docs/plans/phase-10.md §24.2, §24.4): each refusal of part 1 is recorded with its time, its
 * reason and the client's own name, and nothing of what was sent; what is kept is capped, in the table and in memory;
 * and recording never changes a refusal.
 */
@IntegrationTest
@AutoConfigureMockMvc
class McpRefusalLogTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final String SECRET_ARGUMENT = "do-not-keep-this-argument";
    private static final String CALL = McpTestClient.toolCall("search_transactions",
            "{\"query\":\"" + SECRET_ARGUMENT + "\"}");

    private final MockMvc mvc;
    private final JsonMapper json;
    private final McpSwitch mcp;
    private final McpRefusalLog refusals;
    private final JdbcTemplate jdbc;
    private final JdbcClient jdbcClient;
    private final McpTestClient client;

    McpRefusalLogTest(MockMvc mvc, JsonMapper json, McpSwitch mcp, McpRefusalLog refusals, JdbcTemplate jdbc,
                      JdbcClient jdbcClient) {
        this.mvc = mvc;
        this.json = json;
        this.mcp = mcp;
        this.refusals = refusals;
        this.jdbc = jdbc;
        this.jdbcClient = jdbcClient;
        this.client = new McpTestClient(mvc, json);
    }

    @BeforeEach
    @AfterEach
    void empty() {
        mcp.disable();
        jdbc.update("DELETE FROM app_setting WHERE key LIKE 'mcp.%'");
        jdbc.update("DELETE FROM mcp_call");
        jdbc.update("DELETE FROM mcp_refusal");
    }

    private McpRefusalLog logAt(Instant time) {
        McpRefusalLog log = new McpRefusalLog(jdbcClient, Clock.fixed(time, ZoneOffset.UTC));
        log.onOpened();
        return log;
    }

    private List<String> reasons() {
        return jdbc.queryForList("SELECT reason FROM mcp_refusal ORDER BY id", String.class);
    }

    @Test
    void eachRefusalOfTheGateIsRecordedWithItsReason() throws Exception {
        assertThat(client.send("any-token", CALL).getStatus()).isEqualTo(404);
        String token = mcp.enable().token();
        assertThat(client.send("not-the-token", CALL).getStatus()).isEqualTo(401);
        assertThat(client.send(null, CALL).getStatus()).isEqualTo(401);
        assertThat(mvc.perform(McpTestClient.request(token, CALL).with(request -> {
            request.setRemoteAddr("192.168.1.20");
            return request;
        })).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(McpTestClient.request(token, CALL).secure(true)).andReturn().getResponse().getStatus())
                .as("the phone listener").isEqualTo(403);
        assertThat(mvc.perform(get("/mcp").header("Origin", "http://localhost:5173")
                .header("User-Agent", McpTestClient.USER_AGENT)
                .header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus()).isEqualTo(403);

        assertThat(reasons()).containsExactly("OFF", "WRONG_TOKEN", "WRONG_TOKEN", "NOT_LOCAL", "NOT_LOCAL", "ORIGIN");
        assertThat(jdbc.queryForList("SELECT DISTINCT client_name FROM mcp_refusal", String.class))
                .containsExactly(McpTestClient.USER_AGENT);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_call", Integer.class)).as("no tool ran").isZero();
    }

    /** The two filters ahead of the gate refuse first; what they refuse on {@code /mcp} is recorded too. */
    @Test
    void aWebPageAndAForeignHostAreRecordedThoughTheGateNeverSawThem() throws Exception {
        String token = mcp.enable().token();

        MockHttpServletResponse page = mvc.perform(McpTestClient.request(token, CALL)
                .header("Origin", "https://evil.example")).andReturn().getResponse();
        MockHttpServletResponse rebound = mvc.perform(McpTestClient.request(token, CALL).with(request -> {
            request.setServerName("rebound.example");
            return request;
        })).andReturn().getResponse();

        assertThat(page.getStatus()).isEqualTo(403);
        assertThat(page.getContentAsString()).contains("origin-refused");
        assertThat(rebound.getStatus()).isEqualTo(421);
        assertThat(reasons()).containsExactly("ORIGIN", "HOST");
    }

    @Test
    void aRefusalOnAnotherPathIsNotTheServers() throws Exception {
        assertThat(mvc.perform(post("/api/mcp/enable").header("Origin", "https://evil.example")).andReturn()
                .getResponse().getStatus()).isEqualTo(403);
        refusals.onRefusedAhead(new RefusedRequest("/mcpx", "origin-refused", "x"));
        refusals.onRefusedAhead(new RefusedRequest("/api/status", "vault-locked", "x"));
        refusals.onRefusedAhead(new RefusedRequest("/mcp", "some-other-code", "x"));
        refusals.onRefusedAhead(new RefusedRequest(null, "vault-locked", "x"));

        assertThat(reasons()).isEmpty();

        refusals.onRefusedAhead(new RefusedRequest("/mcp", "vault-locked", "x"));
        refusals.onRefusedAhead(new RefusedRequest("/mcp/anything", "host-refused", null));
        assertThat(reasons()).containsExactly("LOCKED", "HOST");
    }

    @Test
    void whatGetsThroughIsNotARefusal() throws Exception {
        String token = mcp.enable().token();

        assertThat(client.call(token, "get_data_coverage", "{}").get("isError").asBoolean()).isFalse();
        // A probe for a stream carried the token: the protocol's 405, not a refusal worth a row.
        assertThat(mvc.perform(get("/mcp").header("Authorization", "Bearer " + token)).andReturn().getResponse()
                .getStatus()).isEqualTo(405);
        // A tool's own error is the call log's.
        assertThat(client.call(token, "get_month_totals", "{\"nope\":1}").get("isError").asBoolean()).isTrue();

        assertThat(reasons()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_call", Integer.class)).isEqualTo(2);
    }

    /** The row is a time, a reason and a name: the table has no column for anything else, and no row holds it. */
    @Test
    void nothingOfTheRequestIsKeptButTheClientsName() throws Exception {
        String token = mcp.enable().token();
        String wrong = "wrong-token-that-must-not-be-kept";

        client.send(wrong, CALL);
        mvc.perform(McpTestClient.request(token, CALL).header("Origin", "https://evil.example")
                .queryParam("token", token)).andReturn();
        mvc.perform(McpTestClient.request(token, CALL).with(request -> {
            request.setRemoteAddr("192.168.1.20");
            return request;
        })).andReturn();

        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns WHERE table_name = 'mcp_refusal'
                ORDER BY ordinal_position""", String.class))
                .containsExactly("id", "refused_at", "reason", "client_name");
        String rows = jdbc.queryForList("SELECT CAST(r AS text) FROM mcp_refusal r", String.class).toString();
        assertThat(reasons()).hasSize(3);
        assertThat(rows).doesNotContain(token).doesNotContain(wrong).doesNotContain(SECRET_ARGUMENT)
                .doesNotContain("192.168.1.20").doesNotContain("evil.example");
        String api = mvc.perform(get("/api/mcp/refusals")).andReturn().getResponse().getContentAsString();
        assertThat(api).doesNotContain(token).doesNotContain(wrong).doesNotContain(SECRET_ARGUMENT)
                .doesNotContain("192.168.1.20").doesNotContain("evil.example");
    }

    @Test
    void theClientsNameIsCappedAndABlankOneIsNone() {
        McpRefusalLog log = logAt(NOW);

        log.record(Reason.WRONG_TOKEN, "n".repeat(250));
        log.record(Reason.WRONG_TOKEN, "   ");
        log.record(Reason.OFF, null);
        log.record(Reason.OFF, "a\u0000b");

        assertThat(jdbc.queryForList("SELECT client_name FROM mcp_refusal ORDER BY id", String.class))
                .containsExactly("n".repeat(100), null, null, "ab");
    }

    /** A flood can't fill the vault: the table keeps its newest 1,000 rows. */
    @Test
    void onlyTheNewestThousandAreKept() {
        jdbc.update("""
                INSERT INTO mcp_refusal (refused_at, reason, client_name)
                SELECT TIMESTAMPTZ '2026-12-20 00:00:00+00' + (n || ' seconds')::interval, 'WRONG_TOKEN', 'flood'
                FROM generate_series(1, 1000) n""");
        McpRefusalLog log = logAt(NOW);

        for (int i = 0; i < 5; i++) {
            log.record(Reason.OFF, "after-" + i);
        }

        assertThat(log.total()).isEqualTo(McpRefusalLog.MAX_KEPT).isEqualTo(1000);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_refusal WHERE reason = 'OFF'", Integer.class))
                .as("the new ones stay").isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT min(refused_at) FROM mcp_refusal", java.sql.Timestamp.class)
                .toInstant()).as("the oldest five went").isEqualTo(Instant.parse("2026-12-20T00:00:06Z"));
    }

    /** While the database is closed (the vault locked) refusals wait in memory, capped, and are written at unlock. */
    @Test
    void whileTheDatabaseIsClosedTheNewestTwoHundredWaitInMemory() {
        McpRefusalLog log = new McpRefusalLog(jdbcClient, Clock.fixed(NOW, ZoneOffset.UTC));

        for (int i = 0; i < McpRefusalLog.MAX_HELD + 50; i++) {
            log.record(Reason.LOCKED, "client-" + i);
        }

        assertThat(log.held()).isEqualTo(McpRefusalLog.MAX_HELD).isEqualTo(200);
        assertThat(reasons()).as("nothing is written while closed").isEmpty();

        log.onOpened();

        assertThat(log.held()).isZero();
        assertThat(reasons()).hasSize(200).containsOnly("LOCKED");
        assertThat(jdbc.queryForList("SELECT client_name FROM mcp_refusal ORDER BY id LIMIT 1", String.class))
                .as("the oldest 50 were dropped").containsExactly("client-50");

        log.onLocking();
        log.record(Reason.LOCKED, "again");
        assertThat(log.held()).isEqualTo(1);
        assertThat(reasons()).hasSize(200);
    }

    @Test
    void aRefusalThatCannotBeWrittenIsHeldAndNeverThrows() {
        McpRefusalLog broken = new McpRefusalLog(null, Clock.fixed(NOW, ZoneOffset.UTC));
        broken.onOpened();

        assertThatCode(() -> broken.record(Reason.WRONG_TOKEN, "client")).doesNotThrowAnyException();
        assertThatCode(() -> broken.onRefusedAhead(new RefusedRequest("/mcp", "vault-locked", "client")))
                .doesNotThrowAnyException();

        assertThat(broken.held()).isEqualTo(2);
    }

    /** The gate answers as before when the record fails: a refusal never depends on its row. */
    @Test
    void theGateRefusesTheSameWhenNothingCanBeRecorded() throws Exception {
        String token = mcp.enable().token();
        jdbc.execute("ALTER TABLE mcp_refusal RENAME TO mcp_refusal_away");
        try {
            MockHttpServletResponse wrong = client.send("not-the-token", CALL);
            assertThat(wrong.getStatus()).isEqualTo(401);
            assertThat(wrong.getContentAsString()).contains("urn:finalysis:problem:token-refused");
            assertThat(client.ok(token, McpTestClient.rpc("tools/list", "{}")).has("result")).isTrue();
        } finally {
            jdbc.execute("ALTER TABLE mcp_refusal_away RENAME TO mcp_refusal");
            refusals.clear();
        }
    }

    @Test
    void settingsCountsWhatCameSinceTheListWasLastOpened() throws Exception {
        logAt(NOW.minusSeconds(60)).record(Reason.WRONG_TOKEN, "a");
        logAt(NOW.minusSeconds(30)).record(Reason.OFF, "b");
        assertThat(status().get("refusedSinceSeen").asLong()).isEqualTo(2);

        // Reading the list changes nothing; saying it was seen does.
        mvc.perform(get("/api/mcp/refusals")).andReturn();
        assertThat(status().get("refusedSinceSeen").asLong()).isEqualTo(2);
        logAt(NOW).markSeen();
        assertThat(status().get("refusedSinceSeen").asLong()).isZero();

        logAt(NOW.plusSeconds(5)).record(Reason.NOT_LOCAL, "c");
        assertThat(status().get("refusedSinceSeen").asLong()).isEqualTo(1);

        assertThat(mvc.perform(post("/api/mcp/refusals/seen")).andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_setting WHERE key = 'mcp.refusals-seen-at'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void theListIsPagedNewestFirstAndLabelsTheName() throws Exception {
        for (int i = 0; i < 5; i++) {
            logAt(NOW.plusSeconds(i)).record(i % 2 == 0 ? Reason.WRONG_TOKEN : Reason.OFF, "client-" + i);
        }

        JsonNode first = json.readTree(mvc.perform(get("/api/mcp/refusals").param("size", "2")).andReturn()
                .getResponse().getContentAsString());
        JsonNode last = json.readTree(mvc.perform(get("/api/mcp/refusals").param("size", "2").param("page", "9"))
                .andReturn().getResponse().getContentAsString());

        assertThat(first.get("clientNameIs").asString()).isEqualTo("SELF_REPORTED");
        assertThat(first.get("total").asLong()).isEqualTo(5);
        assertThat(first.get("pages").asInt()).isEqualTo(3);
        assertThat(first.get("kept").asInt()).isEqualTo(1000);
        assertThat(first.get("previousPage").isNull()).isTrue();
        assertThat(first.get("nextPage").asInt()).isEqualTo(2);
        assertThat(first.get("refusals")).hasSize(2);
        JsonNode newest = first.get("refusals").get(0);
        assertThat(newest.get("clientName").asString()).isEqualTo("client-4");
        assertThat(newest.get("reason").asString()).isEqualTo("WRONG_TOKEN");
        assertThat(java.time.OffsetDateTime.parse(newest.get("refusedAt").asString()).toInstant())
                .isEqualTo(NOW.plusSeconds(4));
        assertThat(newest.propertyNames()).containsExactlyInAnyOrder("id", "refusedAt", "reason", "clientName");
        assertThat(last.get("page").asInt()).as("a page past the end is the last").isEqualTo(3);
        assertThat(last.get("nextPage").isNull()).isTrue();
        assertThat(last.get("previousPage").asInt()).isEqualTo(2);
        assertThat(last.get("refusals")).hasSize(1);
    }

    @Test
    void clearedAndPurgedLikeTheCallLog() throws Exception {
        logAt(NOW.minus(Duration.ofDays(91))).record(Reason.OFF, "old");
        logAt(NOW.minus(Duration.ofDays(89))).record(Reason.OFF, "recent");
        McpRefusalLog log = logAt(NOW);
        McpRetention retention = new McpRetention(new McpCallLog(jdbcClient, Clock.fixed(NOW, ZoneOffset.UTC)), log,
                90, Clock.fixed(NOW, ZoneOffset.UTC));

        retention.atStartup();
        assertThat(jdbc.queryForList("SELECT client_name FROM mcp_refusal", String.class)).containsExactly("recent");

        assertThat(mvc.perform(delete("/api/mcp/refusals")).andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(log.total()).isZero();
    }

    @Test
    void theRefusedRequestsAreThisComputersOnly() throws Exception {
        logAt(NOW).record(Reason.OFF, "kept");
        for (var request : List.of(get("/api/mcp/refusals"), post("/api/mcp/refusals/seen"),
                delete("/api/mcp/refusals"), delete("/api/mcp/calls"), get("/api/mcp/calls/summary"))) {
            MockHttpServletResponse response = mvc.perform(request.with(r -> {
                r.setRemoteAddr("192.168.1.20");
                return r;
            })).andReturn().getResponse();

            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString()).contains("urn:finalysis:problem:local-only");
        }
        assertThat(refusals.total()).isEqualTo(1);
    }

    private JsonNode status() throws Exception {
        return json.readTree(mvc.perform(get("/api/mcp/status")).andReturn().getResponse().getContentAsString());
    }
}
