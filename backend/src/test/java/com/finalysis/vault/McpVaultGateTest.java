package com.finalysis.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.finalysis.mcp.McpSwitch;
import com.finalysis.support.McpTestClient;
import com.finalysis.vault.VaultFakes.FakeDatabaseRuntime;
import com.finalysis.vault.VaultFakes.FakeVaultMount;
import com.finalysis.vault.VaultFakes.MutableVaultClock;
import com.finalysis.vault.VaultFakes.VaultEvents;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server and the vault (docs/plans/phase-10.md §23.3 decisions 2 and 4, §23.4): while the vault is locked every
 * call is refused with a message a client can show; a call is never activity, so auto-lock runs on whatever a client
 * does; and the token, kept in the vault, works again after the next unlock.
 */
@VaultEnabledTest
class McpVaultGateTest {

    private static final String PASSWORD = "mcp gate test password, synthetic";
    private static final String LIST = McpTestClient.rpc("tools/list", "{}");

    private final MockMvc mvc;
    private final JsonMapper json;
    private final VaultService vault;
    private final VaultProperties properties;
    private final FakeVaultMount mount;
    private final FakeDatabaseRuntime runtime;
    private final MutableVaultClock clock;
    private final VaultEvents events;
    private final McpTestClient client;

    McpVaultGateTest(MockMvc mvc, JsonMapper json, VaultService vault, VaultProperties properties,
                     FakeVaultMount mount, FakeDatabaseRuntime runtime, MutableVaultClock clock, VaultEvents events) {
        this.mvc = mvc;
        this.json = json;
        this.vault = vault;
        this.properties = properties;
        this.mount = mount;
        this.runtime = runtime;
        this.clock = clock;
        this.events = events;
        this.client = new McpTestClient(mvc, json);
    }

    @BeforeEach
    void notSetUp() {
        VaultTestState.reset(vault, properties, mount, runtime, events);
    }

    @Test
    void thePathTheGateTreatsAsAClientIsTheServers() {
        assertThat(VaultGate.NOT_ACTIVITY).isEqualTo(McpSwitch.ENDPOINT).isEqualTo(McpTestClient.ENDPOINT);
        assertThat(VaultGate.allowed("POST", "/mcp")).as("gated, not on the allowlist").isFalse();
    }

    @Test
    void whileLockedEveryCallIsRefusedWithAClearMessage() throws Exception {
        vault.setup(PASSWORD);
        String token = enable();
        assertThat(client.ok(token, LIST).get("result").get("tools")).hasSize(13);

        vault.lock("test");

        for (MockHttpServletResponse response : new MockHttpServletResponse[] {
                client.send(token, McpTestClient.toolCall("get_data_coverage", "{}")),
                client.send(token, LIST),
                client.send(null, LIST),
                mvc.perform(get("/mcp").header("Authorization", "Bearer " + token)).andReturn().getResponse()}) {
            String body = response.getContentAsString();
            assertThat(response.getStatus()).isEqualTo(423);
            assertThat(response.getContentType()).startsWith("application/problem+json");
            assertThat(json.readTree(body).get("type").asString()).isEqualTo("urn:finalysis:problem:vault-locked");
            assertThat(json.readTree(body).get("detail").asString())
                    .isEqualTo("The vault is locked, so no tool can run. Unlock it in the app, then try again.");
            assertThat(body).doesNotContain("jsonrpc");
        }
        assertThat(vault.state()).isEqualTo(VaultState.LOCKED);

        // The token is in the vault: the same one works after the unlock, and the calls made while locked left no row.
        assertThat(mvc.perform(post("/api/vault/unlock").contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + PASSWORD + "\"}")).andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(client.ok(token, LIST).get("result").get("tools")).hasSize(13);
        assertThat(mvc.perform(get("/api/mcp/calls")).andReturn().getResponse().getContentAsString())
                .contains("\"calls\":[]");
    }

    /**
     * Part 2 (docs/plans/phase-10.md §24.2): a call refused while locked can't be written, since the database is
     * closed; it waits in memory and is in the refused requests after the next unlock, as {@code LOCKED}, with the
     * client's name and nothing else.
     */
    @Test
    void callsRefusedWhileLockedAreInTheRefusedRequestsAfterTheUnlock() throws Exception {
        vault.setup(PASSWORD);
        String token = enable();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/mcp/refusals"))
                .andReturn();
        vault.lock("test");

        assertThat(client.send(token, McpTestClient.toolCall("get_data_coverage", "{}")).getStatus()).isEqualTo(423);
        assertThat(client.send("not-the-token", LIST).getStatus()).isEqualTo(423);
        // The app's own locked requests are not the server's.
        assertThat(mvc.perform(get("/api/accounts")).andReturn().getResponse().getStatus()).isEqualTo(423);

        assertThat(mvc.perform(post("/api/vault/unlock").contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + PASSWORD + "\"}")).andReturn().getResponse().getStatus()).isEqualTo(204);
        var refusals = json.readTree(mvc.perform(get("/api/mcp/refusals")).andReturn().getResponse()
                .getContentAsString());

        assertThat(refusals.get("total").asLong()).isEqualTo(2);
        for (var refusal : refusals.get("refusals")) {
            assertThat(refusal.get("reason").asString()).isEqualTo("LOCKED");
            assertThat(refusal.get("clientName").asString()).isEqualTo(McpTestClient.USER_AGENT);
        }
        assertThat(refusals.toString()).doesNotContain(token).doesNotContain("not-the-token");
        assertThat(json.readTree(mvc.perform(get("/api/mcp/status")).andReturn().getResponse().getContentAsString())
                .get("refusedSinceSeen").asLong()).isEqualTo(2);
    }

    @Test
    void neverSetUpIsRefusedTheSameWay() throws Exception {
        assertThat(vault.state()).isEqualTo(VaultState.NOT_SET_UP);
        assertThat(client.send("any", LIST).getStatus()).isEqualTo(423);
    }

    @Test
    void aCallIsNotActivitySoAutoLockStillApplies() throws Exception {
        vault.setup(PASSWORD);
        String token = enable();

        clock.advance(Duration.ofMinutes(14));
        assertThat(client.call(token, "get_data_coverage", "{}").get("isError").asBoolean()).isFalse();
        assertThat(client.send(token, LIST).getStatus()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(2));
        vault.tick();

        assertThat(vault.state()).as("16 idle minutes, two MCP calls in between").isEqualTo(VaultState.LOCKED);
        assertThat(client.send(token, LIST).getStatus()).isEqualTo(423);
    }

    /** The contrast: the same two requests to the app's own API keep the vault open. */
    @Test
    void theAppsOwnRequestsStillAre() throws Exception {
        vault.setup(PASSWORD);

        clock.advance(Duration.ofMinutes(14));
        assertThat(mvc.perform(get("/api/mcp/status")).andReturn().getResponse().getStatus()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(2));
        vault.tick();

        assertThat(vault.state()).isEqualTo(VaultState.UNLOCKED);
    }

    private String enable() throws Exception {
        MockHttpServletResponse response = mvc.perform(post("/api/mcp/enable")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return json.readTree(response.getContentAsString()).get("token").asString();
    }
}
