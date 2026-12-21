/**
 * Chat's tools as an MCP server (Phase 10 step 10-17, docs/plans/phase-10.md §23): the second door to the 13 tools,
 * for other AI clients on this computer. The only code that names the MCP SDK. It adds no tool and no way to run one:
 * the list is {@code ToolRegistry}'s and a call is {@code ToolExecutor}'s, as in a chat turn.
 */
package com.finalysis.chat.mcp;
