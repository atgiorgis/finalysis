package com.finalysis.receipt;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Receipt settings ({@code finalysis.receipts}, docs/plans/phase-10.md §20.1).
 *
 * @param minFreeBytes the room an upload must leave free on the vault volume: the database lives there too, and a
 *                     full volume stops it. 64 MB by default
 */
@ConfigurationProperties("finalysis.receipts")
public record ReceiptProperties(@DefaultValue("67108864") long minFreeBytes) {
}
