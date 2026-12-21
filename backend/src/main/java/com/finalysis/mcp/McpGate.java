package com.finalysis.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * The door of {@code /mcp} (docs/plans/phase-10.md §23.2), after the Host check and the vault gate, which has already
 * answered 423 if the vault is locked. In this order:
 * <ol>
 *   <li>a request that is not from this computer to the app's own listener (the phone listener included): 403;</li>
 *   <li>any {@code Origin} header: 403. A browser page is never a client, whatever its origin;</li>
 *   <li>the server off, or forbidden by {@code finalysis.mcp.allowed}: 404;</li>
 *   <li>no bearer token, or the wrong one: 401;</li>
 *   <li>a method other than POST: 405 with {@code Allow: POST}. The server is stateless, so it has no event stream to
 *       open with GET and no session to end with DELETE, and 405 is the specification's answer for both; a client that
 *       probes for a stream carries on with POST.</li>
 * </ol>
 * No refusal says more than its code, and none runs a tool. The first four are recorded once answered, with the time,
 * the reason and the client's own name, nothing else ({@link McpRefusalLog}, docs/plans/phase-10.md §24.2); the 405 is
 * not, since it carried the token and is how a client asks whether there is a stream. What gets through is the protocol's; a 5xx answer of the
 * transport is replaced by a fixed JSON-RPC error, since the transport's own carries a stack trace.
 */
final class McpGate extends OncePerRequestFilter {

    static final String PATH = McpSwitch.ENDPOINT;
    private static final String BEARER = "Bearer ";
    private static final byte[] NOT_HANDLED = """
            {"jsonrpc":"2.0","id":null,"error":{"code":-32603,"message":"The request could not be handled."}}"""
            .getBytes(StandardCharsets.UTF_8);

    private final McpSwitch mcp;
    private final McpRefusalLog refusals;

    McpGate(McpSwitch mcp, McpRefusalLog refusals) {
        this.mcp = mcp;
        this.refusals = refusals;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!LocalRequests.isLocal(request)) {
            refuse(response, 403, "local-only", "Forbidden", "The MCP server answers this computer only.");
            refusals.record(McpRefusalLog.Reason.NOT_LOCAL, request.getHeader("User-Agent"));
            return;
        }
        if (request.getHeader("Origin") != null) {
            refuse(response, 403, "origin-refused", "Forbidden", "The MCP server answers no web page.");
            refusals.record(McpRefusalLog.Reason.ORIGIN, request.getHeader("User-Agent"));
            return;
        }
        McpSwitch.Door door = mcp.door(token(request));
        if (door == McpSwitch.Door.OFF) {
            refuse(response, 404, "mcp-off", "Not Found", "The MCP server is off.");
            refusals.record(McpRefusalLog.Reason.OFF, request.getHeader("User-Agent"));
            return;
        }
        if (door == McpSwitch.Door.REFUSED) {
            response.setHeader("WWW-Authenticate", "Bearer");
            refuse(response, 401, "token-refused", "Unauthorized", "A valid MCP token is required.");
            refusals.record(McpRefusalLog.Reason.WRONG_TOKEN, request.getHeader("User-Agent"));
            return;
        }
        if (!"POST".equals(request.getMethod())) {
            response.setHeader("Allow", "POST");
            refuse(response, 405, "method-not-allowed", "Method Not Allowed",
                    "This MCP server is stateless: POST only, no event stream and no session.");
            return;
        }
        // The transport answers a request it can't handle (a method this server doesn't have, a failed call) with
        // its exception written out as JSON, stack trace included. No client needs that: the status stays, the body
        // becomes a fixed JSON-RPC error.
        ContentCachingResponseWrapper held = new ContentCachingResponseWrapper(response);
        chain.doFilter(request, held);
        if (held.getStatus() >= 500) {
            held.resetBuffer();
            response.setContentType("application/json");
            response.setHeader("Cache-Control", "no-store");
            response.setContentLength(NOT_HANDLED.length);
            response.getOutputStream().write(NOT_HANDLED);
        } else {
            held.copyBodyToResponse();
        }
    }

    private static String token(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return null;
        }
        String token = header.substring(BEARER.length()).strip();
        return token.isEmpty() || token.length() > 200 ? null : token;
    }

    private static void refuse(HttpServletResponse response, int status, String code, String title, String detail)
            throws IOException {
        byte[] body = ("{\"type\":\"urn:finalysis:problem:" + code + "\",\"title\":\"" + title + "\",\"status\":"
                + status + ",\"detail\":\"" + detail + "\"}").getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setHeader("Cache-Control", "no-store");
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }
}
