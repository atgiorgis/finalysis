package com.finalysis.chat;

/**
 * A tool call as a model sent it: a name and its arguments as JSON text. Both are untrusted; neither is ever written to
 * the application log, stored in an error or echoed back. The one place arguments are kept is the MCP call log
 * ({@code mcp_call}, docs/plans/phase-10.md §23.3 decision 5): an outside client's calls, capped, in the vault's
 * database only, for as long as chat history.
 */
public record ToolCall(String name, String arguments) {
}
