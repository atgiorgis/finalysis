package com.finalysis.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An outside MCP client for tests: JSON-RPC over {@code POST /mcp} through MockMvc, as a streamable HTTP client sends
 * it (docs/plans/phase-10.md §23.4). It goes through every filter, so the gate is part of what a test sees.
 */
public final class McpTestClient {

    public static final String ENDPOINT = "/mcp";
    public static final String USER_AGENT = "test-mcp-client/1.0";

    private final MockMvc mvc;
    private final JsonMapper json;

    public McpTestClient(MockMvc mvc, JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    /** A request as a client sends it; the token may be null (no header). */
    public static MockHttpServletRequestBuilder request(String token, String body) {
        MockHttpServletRequestBuilder request = post(ENDPOINT)
                .contentType("application/json")
                .accept("application/json", "text/event-stream")
                .header("User-Agent", USER_AGENT)
                .content(body);
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    public static String rpc(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}";
    }

    public static String toolCall(String tool, String arguments) {
        return rpc("tools/call", "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}");
    }

    public MockHttpServletResponse send(String token, String body) throws Exception {
        return mvc.perform(request(token, body)).andReturn().getResponse();
    }

    /** The JSON-RPC response of a request the gate let through. */
    public JsonNode ok(String token, String body) throws Exception {
        MockHttpServletResponse response = send(token, body);
        String text = response.getContentAsString(StandardCharsets.UTF_8);
        if (response.getStatus() != 200) {
            throw new AssertionError("POST /mcp answered " + response.getStatus() + ": " + text);
        }
        return json.readTree(text);
    }

    /** The {@code result} of a tool call: {@code content[0].text} is what the tool returned. */
    public JsonNode call(String token, String tool, String arguments) throws Exception {
        JsonNode response = ok(token, toolCall(tool, arguments));
        if (response.get("result") == null) {
            throw new AssertionError("no result: " + response);
        }
        return response.get("result");
    }
}
