package com.finalysis.mcp;

import java.sql.ResultSet;
import java.sql.SQLException;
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
        String name = clientName(clientName);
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
                .query(this::call)
                .list();
    }

    /** @param page 1-based; {@code pages} is at least 1 */
    public record Page(List<McpCall> calls, int page, int size, long total, int pages) {
    }

    /**
     * One page of the log, newest first (docs/plans/phase-10.md §24.2).
     *
     * @param client  only this client's calls, by its exact name; null is every client
     * @param unnamed only the calls of clients that sent no name; {@code client} is then ignored
     * @param tool    only this tool's calls; null is every tool
     * @param page    1-based; a page past the end is the last one
     */
    @Transactional(readOnly = true)
    public Page page(String client, boolean unnamed, String tool, int page, int size) {
        String filter = """
                WHERE (CAST(:client AS text) IS NULL OR client_name = :client)
                  AND (NOT :unnamed OR client_name IS NULL)
                  AND (CAST(:tool AS text) IS NULL OR tool = :tool)""";
        String name = unnamed ? null : client;
        long total = jdbc.sql("SELECT count(*) FROM mcp_call " + filter)
                .param("client", name).param("unnamed", unnamed).param("tool", tool).query(Long.class).single();
        int pages = pages(total, size);
        int shown = Math.clamp(page, 1, pages);
        List<McpCall> calls = jdbc.sql("""
                SELECT id, called_at, client_name, tool, arguments, arguments_cut, status, result_bytes,
                       embedding_request
                FROM mcp_call
                """ + filter + " ORDER BY called_at DESC, id DESC LIMIT :size OFFSET :offset")
                .param("client", name).param("unnamed", unnamed).param("tool", tool)
                .param("size", size).param("offset", (long) (shown - 1) * size)
                .query(this::call)
                .list();
        return new Page(calls, shown, size, total, pages);
    }

    /** A client's calls today and in the last 30 days; {@code clientName} null is the clients that sent no name. */
    public record ClientCalls(String clientName, long callsToday, long callsLast30Days) {
    }

    /**
     * @param clients every client in the log, the busiest of the last 30 days first
     * @param tools   every tool in the log, by name
     */
    public record Summary(long callsToday, long callsLast30Days, List<ClientCalls> clients, List<String> tools,
                          OffsetDateTime lastCallAt) {
    }

    /** The counts above the list, all counted in SQL. Today starts at midnight in the clock's zone. */
    @Transactional(readOnly = true)
    public Summary summary() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime today = now.toLocalDate().atStartOfDay(clock.getZone()).toOffsetDateTime();
        OffsetDateTime from = now.minusDays(30).truncatedTo(ChronoUnit.MICROS);
        List<ClientCalls> clients = jdbc.sql("""
                SELECT client_name,
                       count(*) FILTER (WHERE called_at >= :today) AS today,
                       count(*) FILTER (WHERE called_at >= :from) AS last30
                FROM mcp_call GROUP BY client_name
                ORDER BY last30 DESC, client_name NULLS LAST""")
                .param("today", today).param("from", from)
                .query((rs, row) -> new ClientCalls(rs.getString("client_name"), rs.getLong("today"),
                        rs.getLong("last30")))
                .list();
        long[] totals = jdbc.sql("""
                SELECT count(*) FILTER (WHERE called_at >= :today) AS today,
                       count(*) FILTER (WHERE called_at >= :from) AS last30
                FROM mcp_call""")
                .param("today", today).param("from", from)
                .query((rs, row) -> new long[] {rs.getLong("today"), rs.getLong("last30")}).single();
        List<String> tools = jdbc.sql("SELECT DISTINCT tool FROM mcp_call ORDER BY tool").query(String.class).list();
        return new Summary(totals[0], totals[1], clients, tools, lastCallAt());
    }

    /** When the latest call was made; null if the log is empty. */
    @Transactional(readOnly = true)
    public OffsetDateTime lastCallAt() {
        return jdbc.sql("SELECT max(called_at) FROM mcp_call")
                .query((rs, row) -> local(rs.getObject(1, OffsetDateTime.class), clock)).list().get(0);
    }

    /** Deletes every call; returns how many went. The user's "Clear log". */
    @Transactional
    public int clear() {
        return jdbc.sql("DELETE FROM mcp_call").update();
    }

    /** Deletes the calls made before this time; returns how many went. */
    @Transactional
    public int purgeBefore(OffsetDateTime time) {
        return jdbc.sql("DELETE FROM mcp_call WHERE called_at < ?").param(time).update();
    }

    private McpCall call(ResultSet rs, int row) throws SQLException {
        return new McpCall(rs.getLong("id"), local(rs.getObject("called_at", OffsetDateTime.class), clock),
                rs.getString("client_name"), rs.getString("tool"), rs.getString("arguments"),
                rs.getBoolean("arguments_cut"), rs.getString("status"), rs.getInt("result_bytes"),
                rs.getBoolean("embedding_request"));
    }

    /** A stored time at the clock's offset, so the screen shows this computer's time of day. */
    static OffsetDateTime local(OffsetDateTime time, Clock clock) {
        return time == null ? null : time.atZoneSameInstant(clock.getZone()).toOffsetDateTime();
    }

    /** How many pages {@code total} rows make; an empty list is one empty page. */
    static int pages(long total, int size) {
        return (int) Math.max(1, (total + size - 1) / size);
    }

    /** A {@code User-Agent} as stored: stripped, without NUL, cut to 100 characters; null when there is none. */
    static String clientName(String sent) {
        if (sent == null) {
            return null;
        }
        String name = cut(sent.replace("\u0000", "").strip(), MAX_CLIENT_NAME_CHARS).strip();
        return name.isEmpty() ? null : name;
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
