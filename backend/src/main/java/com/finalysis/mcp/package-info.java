/**
 * The MCP server's door (Phase 10 step 10-17, docs/plans/phase-10.md §23): its switch and token, the filter in front
 * of {@code /mcp}, the call log and its API. It knows no feature and no MCP class: the tools behind the door are
 * chat's, wired in {@code com.finalysis.chat.mcp}, which records each call here.
 */
package com.finalysis.mcp;
