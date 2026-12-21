package com.finalysis.mcp;

import java.time.OffsetDateTime;

/**
 * One request the MCP server refused (docs/plans/phase-10.md §24.2). No tool ran, so there is nothing else to say:
 * never an argument, a body, an address or any part of a token.
 *
 * @param clientName the request's {@code User-Agent}, cut to 100 characters: self-reported, not a checked identity;
 *                   null when the client sent none
 */
public record McpRefusal(long id, OffsetDateTime refusedAt, McpRefusalLog.Reason reason, String clientName) {
}
