package com.finalysis.mcp;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The MCP server's settings API (docs/plans/phase-10.md §23.2, §24.2), from this computer only (never the phone
 * listener): the switch, whose {@code enable} is the one response that carries the token, the call log and the
 * refused requests. Settings → Outside AI clients and its log screen are its only callers. No read returns the token
 * or anything derived from it.
 */
@RestController
@RequestMapping("/api/mcp")
class McpController {

    private static final String SELF_REPORTED = "SELF_REPORTED";
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * @param endpoint         the server's path on this listener
     * @param address          the address a client on this computer uses: this listener's port on 127.0.0.1
     * @param lastCallAt       when the latest recorded call was made; null if the call log is empty
     * @param refusedSinceSeen refused requests recorded since the list of them was last opened; 0 when none
     */
    record StatusResponse(boolean allowed, boolean enabled, OffsetDateTime enabledAt, String endpoint, String address,
                          OffsetDateTime lastCallAt, long refusedSinceSeen) {
    }

    /** @param token shown once: only its hash is kept */
    record EnabledResponse(boolean enabled, OffsetDateTime enabledAt, String endpoint, String address, String token) {
    }

    /**
     * @param clientNameIs how far {@code clientName} can be trusted: it is the client's own {@code User-Agent}
     * @param previousPage the page before this one, null on the first
     * @param nextPage     the page after this one, null on the last
     */
    record CallsResponse(String clientNameIs, List<McpCall> calls, int page, int pages, int size, long total,
                         Integer previousPage, Integer nextPage) {
    }

    /** @param day the day "today" counts, in this computer's zone */
    record SummaryResponse(String clientNameIs, String day, long callsToday, long callsLast30Days,
                           List<McpCallLog.ClientCalls> clients, List<String> tools, OffsetDateTime lastCallAt) {
    }

    /** @param kept the most refused requests the app keeps; older ones are deleted as new ones come */
    record RefusalsResponse(String clientNameIs, List<McpRefusal> refusals, int page, int pages, int size,
                            long total, Integer previousPage, Integer nextPage, int kept) {
    }

    private final McpSwitch mcp;
    private final McpCallLog calls;
    private final McpRefusalLog refusals;
    private final Clock clock;

    McpController(McpSwitch mcp, McpCallLog calls, McpRefusalLog refusals, Clock clock) {
        this.mcp = mcp;
        this.calls = calls;
        this.refusals = refusals;
        this.clock = clock;
    }

    @GetMapping("/status")
    ResponseEntity<StatusResponse> status(HttpServletRequest request) {
        local(request);
        return noStore(status(mcp.status(), request));
    }

    /** Turns the server on, or, when it is on, replaces its token: the one before stops working either way. */
    @PostMapping("/enable")
    ResponseEntity<EnabledResponse> enable(HttpServletRequest request) {
        local(request);
        McpSwitch.Enabled enabled = mcp.enable();
        return noStore(new EnabledResponse(true, enabled.status().enabledAt(), McpGate.PATH, address(request),
                enabled.token()));
    }

    @PostMapping("/disable")
    ResponseEntity<StatusResponse> disable(HttpServletRequest request) {
        local(request);
        return noStore(status(mcp.disable(), request));
    }

    /**
     * The call log, newest first.
     *
     * @param client  only this client's calls, by its exact name
     * @param unnamed only the calls of clients that sent no name
     * @param tool    only this tool's calls
     */
    @GetMapping("/calls")
    ResponseEntity<CallsResponse> calls(HttpServletRequest request,
                                        @RequestParam(required = false) String client,
                                        @RequestParam(defaultValue = "false") boolean unnamed,
                                        @RequestParam(required = false) String tool,
                                        @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "50") int size) {
        local(request);
        McpCallLog.Page found = calls.page(blankToNull(client), unnamed, blankToNull(tool), Math.max(page, 1),
                Math.clamp(size, 1, MAX_PAGE_SIZE));
        return noStore(new CallsResponse(SELF_REPORTED, found.calls(), found.page(), found.pages(), found.size(),
                found.total(), previous(found.page()), next(found.page(), found.pages())));
    }

    @GetMapping("/calls/summary")
    ResponseEntity<SummaryResponse> summary(HttpServletRequest request) {
        local(request);
        McpCallLog.Summary summary = calls.summary();
        return noStore(new SummaryResponse(SELF_REPORTED, LocalDate.now(clock).toString(),
                summary.callsToday(), summary.callsLast30Days(), summary.clients(), summary.tools(),
                summary.lastCallAt()));
    }

    /** "Clear log": every recorded call goes. The refused requests are apart and stay. */
    @DeleteMapping("/calls")
    ResponseEntity<Void> clearCalls(HttpServletRequest request) {
        local(request);
        calls.clear();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/refusals")
    ResponseEntity<RefusalsResponse> refusals(HttpServletRequest request,
                                              @RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        local(request);
        McpRefusalLog.Page found = refusals.page(Math.max(page, 1), Math.clamp(size, 1, MAX_PAGE_SIZE));
        return noStore(new RefusalsResponse(SELF_REPORTED, found.refusals(), found.page(), found.pages(),
                found.size(), found.total(), previous(found.page()), next(found.page(), found.pages()),
                McpRefusalLog.MAX_KEPT));
    }

    /** The list was opened: Settings stops counting what is in it now. A write, so reading the list changes nothing. */
    @PostMapping("/refusals/seen")
    ResponseEntity<Void> seen(HttpServletRequest request) {
        local(request);
        refusals.markSeen();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/refusals")
    ResponseEntity<Void> clearRefusals(HttpServletRequest request) {
        local(request);
        refusals.clear();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @ExceptionHandler(McpException.class)
    ResponseEntity<ProblemDetail> handle(McpException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.status(), ex.getMessage());
        problem.setType(URI.create("urn:finalysis:problem:" + ex.code()));
        return ResponseEntity.status(ex.status()).cacheControl(CacheControl.noStore()).body(problem);
    }

    private StatusResponse status(McpSwitch.Status status, HttpServletRequest request) {
        return new StatusResponse(status.allowed(), status.enabled(), status.enabledAt(), McpGate.PATH,
                address(request), calls.lastCallAt(), refusals.sinceSeen());
    }

    /**
     * Where a client on this computer finds the server: the port this request arrived on (the app's own listener,
     * since the request is local), on 127.0.0.1. From the connection, never from a header.
     */
    private static String address(HttpServletRequest request) {
        return "http://127.0.0.1:" + request.getLocalPort() + McpGate.PATH;
    }

    private static Integer previous(int page) {
        return page > 1 ? page - 1 : null;
    }

    private static Integer next(int page, int pages) {
        return page < pages ? page + 1 : null;
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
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
