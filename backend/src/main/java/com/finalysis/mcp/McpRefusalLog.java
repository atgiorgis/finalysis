package com.finalysis.mcp;

import com.finalysis.config.RefusedRequest;
import com.finalysis.vault.VaultLocking;
import com.finalysis.vault.VaultUnlocked;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The MCP server's refused requests (docs/plans/phase-10.md §24.2), the one writer and reader of {@code mcp_refusal},
 * apart from the call log: a refused request ran no tool. A row is a time, a reason and the client's own name for
 * itself, and nothing of what was sent.
 *
 * <p><b>Capped twice.</b> The table keeps its newest {@link #MAX_KEPT} rows: each insert deletes what is beyond them,
 * so a flood of refused requests replaces old rows and never grows the vault. And while the database is closed (the
 * vault locked, which is itself a reason) the newest {@link #MAX_HELD} refusals wait in memory and are written at the
 * next unlock; quitting the app before that loses them.
 *
 * <p>{@link #record} never throws: a refusal stands whether or not it could be recorded.
 */
@Component
public class McpRefusalLog {

    public static final int MAX_KEPT = 1000;
    static final int MAX_HELD = 200;
    static final String SEEN_AT = "mcp.refusals-seen-at";

    private static final Logger log = LoggerFactory.getLogger(McpRefusalLog.class);

    /** Why a request was refused, in the order the filters check. */
    public enum Reason {
        /** A {@code Host} header that is not this computer (421, the Host check). */
        HOST,
        /** A web page: any {@code Origin} header (403, the Host and Origin check or the MCP gate). */
        ORIGIN,
        /** The vault was locked or not set up (423, the vault gate). */
        LOCKED,
        /** Another address, or the phone listener (403). */
        NOT_LOCAL,
        /** The server was off or forbidden (404). */
        OFF,
        /** No bearer token, or not the current one (401). The token itself is never kept. */
        WRONG_TOKEN
    }

    /** @param page 1-based; {@code pages} is at least 1 */
    public record Page(List<McpRefusal> refusals, int page, int size, long total, int pages) {
    }

    private record Held(OffsetDateTime at, Reason reason, String clientName) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Deque<Held> held = new ArrayDeque<>();
    private volatile boolean open;

    public McpRefusalLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Records a refusal, in the database while it is open and in memory until it opens otherwise.
     *
     * @param clientName the {@code User-Agent} as sent; cut here, blank is none
     */
    public void record(Reason reason, String clientName) {
        Held refusal = new Held(OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), reason,
                McpCallLog.clientName(clientName));
        if (open && write(refusal)) {
            return;
        }
        synchronized (held) {
            held.addLast(refusal);
            while (held.size() > MAX_HELD) {
                held.removeFirst();
            }
        }
    }

    /** What the filters ahead of the MCP gate refused on the server's path. */
    @EventListener
    public void onRefusedAhead(RefusedRequest refused) {
        String path = refused.path();
        if (path == null || !(path.equals(McpSwitch.ENDPOINT) || path.startsWith(McpSwitch.ENDPOINT + "/"))) {
            return;
        }
        Reason reason = switch (refused.code()) {
            case "host-refused" -> Reason.HOST;
            case "origin-refused" -> Reason.ORIGIN;
            case "vault-locked" -> Reason.LOCKED;
            default -> null;
        };
        if (reason != null) {
            record(reason, refused.userAgent());
        }
    }

    /** The database is open: what waited in memory is written, oldest first. */
    @EventListener(VaultUnlocked.class)
    public void onOpened() {
        open = true;
        List<Held> waiting;
        synchronized (held) {
            waiting = new ArrayList<>(held);
            held.clear();
        }
        int written = 0;
        for (Held refusal : waiting) {
            if (write(refusal)) {
                written++;
            }
        }
        if (!waiting.isEmpty()) {
            log.info("mcp refusals written after unlock count={} of={}", written, waiting.size());
        }
    }

    @EventListener(VaultLocking.class)
    public void onLocking() {
        open = false;
    }

    /** Newest first. */
    public Page page(int page, int size) {
        long total = total();
        int pages = McpCallLog.pages(total, size);
        int shown = Math.clamp(page, 1, pages);
        List<McpRefusal> refusals = jdbc.sql("""
                SELECT id, refused_at, reason, client_name FROM mcp_refusal
                ORDER BY refused_at DESC, id DESC LIMIT ? OFFSET ?""")
                .params(size, (long) (shown - 1) * size)
                .query((rs, row) -> new McpRefusal(rs.getLong("id"),
                        McpCallLog.local(rs.getObject("refused_at", OffsetDateTime.class), clock),
                        Reason.valueOf(rs.getString("reason")), rs.getString("client_name")))
                .list();
        return new Page(refusals, shown, size, total, pages);
    }

    public long total() {
        return jdbc.sql("SELECT count(*) FROM mcp_refusal").query(Long.class).single();
    }

    /** How many were refused since {@link #markSeen()} was last called; all of them, if never. */
    public long sinceSeen() {
        OffsetDateTime seen = seenAt();
        return seen == null ? total()
                : jdbc.sql("SELECT count(*) FROM mcp_refusal WHERE refused_at > ?").param(seen).query(Long.class)
                        .single();
    }

    /** The user looked at the list: what is in it now is no longer new. */
    public void markSeen() {
        jdbc.sql("""
                INSERT INTO app_setting (key, value) VALUES (?, ?)
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""")
                .params(SEEN_AT, OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS).toString()).update();
    }

    /** Deletes every refusal, those waiting in memory included; returns how many rows went. */
    public int clear() {
        synchronized (held) {
            held.clear();
        }
        return jdbc.sql("DELETE FROM mcp_refusal").update();
    }

    /** Deletes the refusals before this time; returns how many went. */
    public int purgeBefore(OffsetDateTime time) {
        return jdbc.sql("DELETE FROM mcp_refusal WHERE refused_at < ?").param(time).update();
    }

    /** How many wait in memory for the database to open. */
    int held() {
        synchronized (held) {
            return held.size();
        }
    }

    private OffsetDateTime seenAt() {
        try {
            return jdbc.sql("SELECT value FROM app_setting WHERE key = ?").param(SEEN_AT).query(String.class)
                    .optional().map(OffsetDateTime::parse).orElse(null);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** One insert, then the cap. False if the database refused it (closed under us): the caller holds the refusal. */
    private boolean write(Held refusal) {
        try {
            jdbc.sql("INSERT INTO mcp_refusal (refused_at, reason, client_name) VALUES (?, ?, ?)")
                    .params(refusal.at(), refusal.reason().name(), refusal.clientName()).update();
            jdbc.sql("""
                    DELETE FROM mcp_refusal WHERE id IN (
                        SELECT id FROM mcp_refusal ORDER BY refused_at DESC, id DESC OFFSET ?)""")
                    .param(MAX_KEPT).update();
            return true;
        } catch (RuntimeException e) {
            // The class only: nothing of the request belongs in the application log.
            log.warn("mcp refusal not written reason={} error={}", refusal.reason(), e.getClass().getSimpleName());
            return false;
        }
    }
}
