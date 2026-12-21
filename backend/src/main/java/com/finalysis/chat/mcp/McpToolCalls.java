package com.finalysis.chat.mcp;

import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.mcp.McpCallLog;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * One tool call from an outside client (docs/plans/phase-10.md §23.2): through {@link ToolExecutor}, as a chat turn's
 * call goes, so the name check, the closed parameters, the read-only transaction, the account aliases, the merchant
 * redaction, the payload guard and the size cap are the same code. What differs from a turn:
 * <ul>
 *   <li>there is no turn, so each call gets its own {@link OutboundTurn}: a result is what the first call of a chat
 *       turn returns, and its refs start again at 1;</li>
 *   <li>none of the turn's limits apply (rounds, calls, tokens, cost), since no model of ours is called, except by
 *       {@code search_transactions}, which embeds its checked search text as it does in a turn;</li>
 *   <li>nothing is grounded or cited: there is no answer here to check;</li>
 *   <li>the call is recorded in the MCP call log before its result is returned. A call that can't be recorded returns
 *       nothing.</li>
 * </ul>
 */
@Component
public class McpToolCalls {

    private static final Logger log = LoggerFactory.getLogger(McpToolCalls.class);

    /**
     * @param json  what the client receives: the JSON a chat turn's model would
     * @param error whether it is a tool error (any status but {@link ToolStatus#OK})
     */
    public record Result(String json, boolean error) {
    }

    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final McpCallLog calls;
    private final JsonMapper json;

    public McpToolCalls(ToolExecutor executor, OutboundTurnFactory turns, McpCallLog calls, JsonMapper json) {
        this.executor = executor;
        this.turns = turns;
        this.calls = calls;
        this.json = json;
    }

    /**
     * @param tool       a name of the registry; the server offers no other
     * @param arguments  the call's arguments as the protocol parsed them; null is none
     * @param clientName the request's {@code User-Agent}, self-reported; may be null
     * @throws IllegalStateException with a fixed message, if the call could not be run or recorded
     */
    public Result call(String tool, Map<String, Object> arguments, String clientName) {
        try {
            String text = json.writeValueAsString(arguments == null ? Map.of() : arguments);
            OutboundTurn turn = turns.start();
            ToolOutcome outcome = executor.execute(new ToolCall(tool, text), turn);
            calls.record(clientName, tool, text, outcome.status().name(),
                    outcome.json().getBytes(StandardCharsets.UTF_8).length, turn.embeddingRequests() > 0);
            return new Result(outcome.json(), outcome.status() != ToolStatus.OK);
        } catch (RuntimeException e) {
            // The class only: the message could quote the client's arguments.
            log.warn("mcp call tool={} failed error={}", tool, e.getClass().getSimpleName());
            throw new IllegalStateException("The call could not be completed.");
        }
    }
}
