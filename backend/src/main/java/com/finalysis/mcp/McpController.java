package com.finalysis.mcp;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The MCP server's settings API (docs/plans/phase-10.md §23.2), from this computer only (never the phone listener):
 * the switch, whose {@code enable} is the one response that carries the token, and the call log. Part 2 puts a screen
 * on it.
 */
@RestController
@RequestMapping("/api/mcp")
class McpController {

    /** @param endpoint the server's path on this listener */
    record StatusResponse(boolean allowed, boolean enabled, OffsetDateTime enabledAt, String endpoint) {

        static StatusResponse of(McpSwitch.Status status) {
            return new StatusResponse(status.allowed(), status.enabled(), status.enabledAt(), McpGate.PATH);
        }
    }

    /** @param token shown once: only its hash is kept */
    record EnabledResponse(boolean enabled, OffsetDateTime enabledAt, String endpoint, String token) {
    }

    /** @param clientNameIs how far {@code clientName} can be trusted: it is the client's own {@code User-Agent} */
    record CallsResponse(String clientNameIs, List<McpCall> calls) {
    }

    private final McpSwitch mcp;
    private final McpCallLog calls;

    McpController(McpSwitch mcp, McpCallLog calls) {
        this.mcp = mcp;
        this.calls = calls;
    }

    @GetMapping("/status")
    ResponseEntity<StatusResponse> status(HttpServletRequest request) {
        local(request);
        return noStore(StatusResponse.of(mcp.status()));
    }

    @PostMapping("/enable")
    ResponseEntity<EnabledResponse> enable(HttpServletRequest request) {
        local(request);
        McpSwitch.Enabled enabled = mcp.enable();
        return noStore(new EnabledResponse(true, enabled.status().enabledAt(), McpGate.PATH, enabled.token()));
    }

    @PostMapping("/disable")
    ResponseEntity<StatusResponse> disable(HttpServletRequest request) {
        local(request);
        return noStore(StatusResponse.of(mcp.disable()));
    }

    @GetMapping("/calls")
    ResponseEntity<CallsResponse> calls(HttpServletRequest request,
                                        @RequestParam(defaultValue = "50") int limit) {
        local(request);
        return noStore(new CallsResponse("SELF_REPORTED", calls.latest(Math.clamp(limit, 1, 200))));
    }

    @ExceptionHandler(McpException.class)
    ResponseEntity<ProblemDetail> handle(McpException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.status(), ex.getMessage());
        problem.setType(URI.create("urn:finalysis:problem:" + ex.code()));
        return ResponseEntity.status(ex.status()).cacheControl(CacheControl.noStore()).body(problem);
    }

    private static void local(HttpServletRequest request) {
        if (!LocalRequests.isLocal(request)) {
            throw new McpException(McpException.Kind.NOT_LOCAL);
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
