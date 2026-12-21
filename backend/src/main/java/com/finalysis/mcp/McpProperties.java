package com.finalysis.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code finalysis.mcp}.
 *
 * @param allowed whether the MCP server may be turned on at all. It never turns it on: that is the stored setting,
 *                changed by {@code POST /api/mcp/enable}. False forbids it, whatever is stored.
 */
@ConfigurationProperties("finalysis.mcp")
public record McpProperties(@DefaultValue("true") boolean allowed) {
}
