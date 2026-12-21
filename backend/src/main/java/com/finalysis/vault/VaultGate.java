package com.finalysis.vault;

import com.finalysis.config.RefusedRequest;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The locked-mode gate (docs/plans/phase-8.md §5.1, §5.2), ahead of every other filter: unless the vault is unlocked,
 * every request gets 423 with a {@code vault-locked} problem and no detail, except the allowlist. While unlocked it
 * counts gated requests in flight (a lock waits for them) and counts them as activity for the idle lock. A request
 * after the machine slept locks first and is refused.
 *
 * <p>The MCP server's path ({@code /mcp}, docs/plans/phase-10.md §23.3 decisions 2 and 4) is gated like any other, with
 * two differences: its calls are not activity, so an outside client that keeps calling can't keep the vault open, and
 * its 423 carries a {@code detail}, since the reader is a client's log and not the app's lock screen.
 *
 * <p>Each 423 is published as a {@link RefusedRequest} once it is answered (docs/plans/phase-10.md §24.2), so the MCP
 * server can count the calls it refused while locked; the gate itself keeps nothing.
 */
final class VaultGate extends OncePerRequestFilter {

    /** Always admitted, never counted as activity. Setup, unlock, recovery and lock check the state themselves. */
    static final Set<String> ALLOWED = Set.of(
            "GET /api/status",
            "POST /api/vault/setup",
            "POST /api/vault/unlock",
            "POST /api/vault/recover",
            "POST /api/vault/lock",
            "GET /actuator/health");

    /** Gated, counted in flight, but never activity for the idle lock: outside clients, not the person at the app. */
    static final String NOT_ACTIVITY = "/mcp";

    private static final byte[] LOCKED = """
            {"type":"urn:finalysis:problem:vault-locked","title":"Locked","status":423}"""
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] LOCKED_FOR_A_CLIENT = """
            {"type":"urn:finalysis:problem:vault-locked","title":"Locked","status":423,\
            "detail":"The vault is locked, so no tool can run. Unlock it in the app, then try again."}"""
            .getBytes(StandardCharsets.UTF_8);

    private final VaultService vault;
    private final VaultRequests requests;
    private final ApplicationEventPublisher events;

    VaultGate(VaultService vault, VaultRequests requests, ApplicationEventPublisher events) {
        this.vault = vault;
        this.requests = requests;
        this.events = events;
    }

    static boolean allowed(String method, String path) {
        return ALLOWED.contains(method + " " + path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (allowed(request.getMethod(), path)) {
            chain.doFilter(request, response);
            return;
        }
        if (!vault.enabled()) {
            chain.doFilter(request, response);
            return;
        }
        boolean client = path.equals(NOT_ACTIVITY) || path.startsWith(NOT_ACTIVITY + "/");
        byte[] locked = client ? LOCKED_FOR_A_CLIENT : LOCKED;
        if (vault.lockIfSlept() || vault.state() != VaultState.UNLOCKED) {
            refuse(response, locked);
            RefusedRequest.publish(events, request, "vault-locked");
            return;
        }
        // The vault's own gated endpoints (password, activity) take the transition lock; a lock waiting for them
        // would wait on itself, so they are not counted as in flight.
        boolean counted = !path.startsWith("/api/vault/");
        if (counted) {
            requests.enter();
        }
        try {
            if (vault.state() != VaultState.UNLOCKED) { // a lock began between the check and enter()
                refuse(response, locked);
                RefusedRequest.publish(events, request, "vault-locked");
                return;
            }
            if (!client) {
                vault.touch();
            }
            chain.doFilter(request, response);
        } finally {
            if (counted) {
                requests.exit();
            }
        }
    }

    private static void refuse(HttpServletResponse response, byte[] body) throws IOException {
        response.setStatus(423);
        response.setContentType("application/problem+json");
        response.setHeader("Cache-Control", "no-store");
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }
}
