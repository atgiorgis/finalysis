package com.finalysis.mcp;

import org.springframework.http.HttpStatus;

/** A refusal of the MCP settings API, with its problem code and fixed message. */
public class McpException extends RuntimeException {

    public enum Kind {
        NOT_ALLOWED(HttpStatus.CONFLICT, "mcp-not-allowed",
                "The MCP server is forbidden by configuration (finalysis.mcp.allowed=false)."),
        NOT_LOCAL(HttpStatus.FORBIDDEN, "local-only", "The MCP server is managed from this computer only.");

        private final HttpStatus status;
        private final String code;
        private final String message;

        Kind(HttpStatus status, String code, String message) {
            this.status = status;
            this.code = code;
            this.message = message;
        }
    }

    private final Kind kind;

    public McpException(Kind kind) {
        super(kind.message);
        this.kind = kind;
    }

    HttpStatus status() {
        return kind.status;
    }

    String code() {
        return kind.code;
    }
}
