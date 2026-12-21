package com.finalysis.chat.mcp;

import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.mcp.McpSwitch;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server (docs/plans/phase-10.md §23.1, §23.2): stateless streamable HTTP on {@code POST /mcp}, inside the
 * backend. Stateless because the server only answers tool calls: no session, no event stream held open (the vault's
 * lock waits for requests in flight), nothing to notify. Built by hand and not by Spring AI's starter, so its tools
 * are exactly {@link ToolRegistry#definitions()}: name, description and input schema as chat sends them, without the
 * category names a turn adds from its context block. The one thing a listed tool has that chat's definition
 * doesn't is the protocol's read-only annotation, {@link #READ_ONLY}. Who may reach it is {@code com.finalysis.mcp}'s gate; this class
 * is always wired and answers only what the gate lets through.
 */
@Configuration(proxyBeanMethods = false)
public class McpToolServer {

    /** The path, as the gate in {@code com.finalysis.mcp} guards it. */
    static final String ENDPOINT = McpSwitch.ENDPOINT;
    static final String SERVER_NAME = "finalysis";
    static final String SERVER_VERSION = "1";
    private static final String USER_AGENT = "user-agent";

    /**
     * The protocol's read-only marker, the same on every tool (docs/plans/phase-10.md §24.2): no tool changes anything,
     * which {@code ChatReadOnlyTest} and the executor's read-only transaction hold, and which this only tells the
     * client. Added here and nowhere else: chat's definitions have no such field, so what Corgi's model is sent, and
     * its token figures, are untouched. Only this hint is set; the others stay absent, since nothing here decides them.
     */
    static final McpSchema.ToolAnnotations READ_ONLY = McpSchema.ToolAnnotations.builder().readOnlyHint(true).build();

    @Bean
    WebMvcStatelessServerTransport mcpTransport() {
        return WebMvcStatelessServerTransport.builder()
                .jsonMapper(protocolJson())
                .messageEndpoint(ENDPOINT)
                .contextExtractor(request -> {
                    String agent = request.headers().firstHeader("User-Agent");
                    return agent == null ? McpTransportContext.EMPTY
                            : McpTransportContext.create(Map.of(USER_AGENT, agent));
                })
                .build();
    }

    @Bean(destroyMethod = "close")
    McpStatelessSyncServer mcpServer(WebMvcStatelessServerTransport transport, ToolRegistry registry,
                                     McpToolCalls calls) {
        McpJsonMapper json = protocolJson();
        List<SyncToolSpecification> tools = registry.definitions().stream()
                .map(definition -> tool(definition, json, calls))
                .toList();
        return McpServer.sync(transport)
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .jsonMapper(json)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                // The executor checks the arguments, with the errors chat's model gets: none repeats a value.
                .validateToolInputs(false)
                .immediateExecution(true)
                .tools(tools)
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> mcpRoutes(WebMvcStatelessServerTransport transport) {
        return transport.getRouterFunction();
    }

    private static SyncToolSpecification tool(ToolRegistry.Definition definition, McpJsonMapper json,
                                              McpToolCalls calls) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(definition.name())
                .description(definition.description())
                .inputSchema(json, definition.inputSchema())
                .annotations(READ_ONLY)
                .build();
        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((context, request) -> {
                    Object agent = context.get(USER_AGENT);
                    McpToolCalls.Result result = calls.call(definition.name(), request.arguments(),
                            agent instanceof String name ? name : null);
                    return McpSchema.CallToolResult.builder()
                            .addTextContent(result.json())
                            .isError(result.error())
                            .build();
                })
                .build();
    }

    /** The protocol's own JSON, apart from the API's mapper and its settings. */
    private static McpJsonMapper protocolJson() {
        return new JacksonMcpJsonMapper(JsonMapper.builder().build());
    }
}
