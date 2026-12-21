package com.finalysis.mcp;

import java.time.OffsetDateTime;

/**
 * One recorded tool call of an outside client.
 *
 * @param clientName       the request's {@code User-Agent}, cut to 100 characters: self-reported, not a checked
 *                         identity; null when the client sent none
 * @param arguments        the call's arguments as JSON text, cut to {@link McpCallLog#MAX_ARGUMENT_CHARS}
 * @param argumentsCut     whether {@code arguments} was cut
 * @param status           the tool's outcome ({@code OK}, {@code INVALID_ARGUMENTS}, …)
 * @param resultBytes      the size of what the client received, in UTF-8 bytes
 * @param embeddingRequest whether the call asked the active path's embedding model for a vector
 */
public record McpCall(long id, OffsetDateTime calledAt, String clientName, String tool, String arguments,
                      boolean argumentsCut, String status, int resultBytes, boolean embeddingRequest) {
}
