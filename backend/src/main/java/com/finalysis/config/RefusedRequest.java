package com.finalysis.config;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Published by the two filters ahead of every other (the Host and Origin checks, the vault gate) after they refused a
 * request, so a package behind them can keep a record of refusals on its own path without either filter knowing it
 * (docs/plans/phase-10.md §24.2: the MCP server's refused requests). It says nothing the refusal didn't.
 *
 * @param path      the request's path inside the app
 * @param code      the refusal's problem code ({@code host-refused}, {@code origin-refused}, {@code vault-locked})
 * @param userAgent the request's {@code User-Agent} as sent: self-reported and untrusted; null when none
 */
public record RefusedRequest(String path, String code, String userAgent) {

    private static final Logger log = LoggerFactory.getLogger(RefusedRequest.class);

    /**
     * Publishes the refusal after its response was written. A listener's failure never reaches the filter: the
     * refusal stands whatever happens to its record.
     */
    public static void publish(ApplicationEventPublisher events, HttpServletRequest request, String code) {
        try {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            events.publishEvent(new RefusedRequest(path, code, request.getHeader("User-Agent")));
        } catch (RuntimeException e) {
            log.warn("refused request not published code={} error={}", code, e.getClass().getSimpleName());
        }
    }
}
