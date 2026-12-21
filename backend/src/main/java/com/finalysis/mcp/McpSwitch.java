package com.finalysis.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The MCP server's switch (docs/plans/phase-10.md §23.2), in {@code app_setting}: off until turned on, and then a
 * token every request must present. The token is 32 random bytes, returned once by {@link #enable()}; only its
 * SHA-256 is stored, so it can't be shown again, and turning the server on again replaces it. Read only while the
 * database is open.
 */
@Component
public class McpSwitch {

    /** The server's path on the app's own listener. */
    public static final String ENDPOINT = "/mcp";

    static final String ENABLED = "mcp.enabled";
    static final String TOKEN_SHA256 = "mcp.token-sha256";
    static final String ENABLED_AT = "mcp.enabled-at";

    /**
     * @param allowed   {@code finalysis.mcp.allowed}
     * @param enabled   whether the server answers: allowed, and turned on
     * @param enabledAt when it was last turned on; null while off
     */
    public record Status(boolean allowed, boolean enabled, OffsetDateTime enabledAt) {
    }

    /** A new token, with the status it was made for. The only place a token exists in clear. */
    public record Enabled(String token, Status status) {
    }

    private final JdbcClient jdbc;
    private final McpProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public McpSwitch(JdbcClient jdbc, McpProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    /** Turns the server on with a new token; a token made earlier stops working. */
    @Transactional
    public Enabled enable() {
        if (!properties.allowed()) {
            throw new McpException(McpException.Kind.NOT_ALLOWED);
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        upsert(ENABLED, "true");
        upsert(TOKEN_SHA256, HexFormat.of().formatHex(sha256(token)));
        upsert(ENABLED_AT, now.toString());
        return new Enabled(token, new Status(true, true, now));
    }

    /** Turns the server off and forgets the token. */
    @Transactional
    public Status disable() {
        upsert(ENABLED, "false");
        jdbc.sql("DELETE FROM app_setting WHERE key IN (?, ?)").params(TOKEN_SHA256, ENABLED_AT).update();
        return new Status(properties.allowed(), false, null);
    }

    @Transactional(readOnly = true)
    public Status status() {
        Map<String, String> values = values();
        boolean on = on(values);
        return new Status(properties.allowed(), on, on ? time(values.get(ENABLED_AT)) : null);
    }

    /** How a presented token fares; the token is compared in constant time, and never kept. */
    enum Door { OFF, REFUSED, OPEN }

    @Transactional(readOnly = true)
    Door door(String presented) {
        Map<String, String> values = values();
        if (!on(values)) {
            return Door.OFF;
        }
        byte[] stored;
        try {
            stored = HexFormat.of().parseHex(values.get(TOKEN_SHA256));
        } catch (IllegalArgumentException e) {
            return Door.REFUSED;
        }
        return presented != null && MessageDigest.isEqual(stored, sha256(presented)) ? Door.OPEN : Door.REFUSED;
    }

    private boolean on(Map<String, String> values) {
        return properties.allowed() && "true".equals(values.get(ENABLED)) && values.get(TOKEN_SHA256) != null;
    }

    private Map<String, String> values() {
        return jdbc.sql("SELECT key, value FROM app_setting WHERE key IN (?, ?, ?)")
                .params(ENABLED, TOKEN_SHA256, ENABLED_AT)
                .query((rs, row) -> Map.entry(rs.getString("key"), rs.getString("value"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static OffsetDateTime time(String text) {
        try {
            return Optional.ofNullable(text).map(OffsetDateTime::parse).orElse(null);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private void upsert(String key, String value) {
        jdbc.sql("""
                INSERT INTO app_setting (key, value) VALUES (?, ?)
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""")
                .params(key, value).update();
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
