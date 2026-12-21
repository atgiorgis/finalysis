package com.finalysis.mcp;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The MCP call log (docs/plans/phase-10.md §23.2), the one writer and reader of {@code mcp_call}: a row per tool call,
 * in the database and so inside the vault. Arguments are an outside client's text: stored here, capped, and never
 * written to the application log.
 */
@Component
public class McpCallLog {

    public static final int MAX_ARGUMENT_CHARS = 4000;
    public static final int MAX_CLIENT_NAME_CHARS = 100;

    private final JdbcClient jdbc;
    private final Clock clock;

    public McpCallLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * @param clientName the {@code User-Agent} as sent; cut here, blank is none
     * @param arguments  the arguments as JSON text; cut here
     */
    @Transactional
    public void record(String clientName, String tool, String arguments, String status, int resultBytes,
                       boolean embeddingRequest) {
        String name = clientName == null || clientName.isBlank() ? null : cut(clientName.strip().replace("\u0000", ""), MAX_CLIENT_NAME_CHARS);
        String text = arguments == null ? "" : arguments.replace("\u0000", "");
        jdbc.sql("""
                INSERT INTO mcp_call (called_at, client_name, tool, arguments, arguments_cut, status, result_bytes,
                                      embedding_request)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), name, tool,
                        cut(text, MAX_ARGUMENT_CHARS), text.length() > MAX_ARGUMENT_CHARS, status, resultBytes,
                        embeddingRequest)
                .update();
    }

    /** The latest calls, newest first. */
    @Transactional(readOnly = true)
    public List<McpCall> latest(int limit) {
        return jdbc.sql("""
                SELECT id, called_at, client_name, tool, arguments, arguments_cut, status, result_bytes,
                       embedding_request
                FROM mcp_call ORDER BY called_at DESC, id DESC LIMIT ?""")
                .param(limit)
                .query((rs, row) -> new McpCall(rs.getLong("id"), rs.getObject("called_at", OffsetDateTime.class),
                        rs.getString("client_name"), rs.getString("tool"), rs.getString("arguments"),
                        rs.getBoolean("arguments_cut"), rs.getString("status"), rs.getInt("result_bytes"),
                        rs.getBoolean("embedding_request")))
                .list();
    }

    /** Deletes the calls made before this time; returns how many went. */
    @Transactional
    public int purgeBefore(OffsetDateTime time) {
        return jdbc.sql("DELETE FROM mcp_call WHERE called_at < ?").param(time).update();
    }

    /** Cut by code point, so a cut never leaves half a character. */
    private static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }
}
