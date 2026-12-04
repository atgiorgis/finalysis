package com.finalysis.analytics;

import java.time.LocalDate;

/**
 * When a merchant was first and last seen in all the data (docs/plans/phase-10.md §15.2 d): the dates of its earliest
 * and latest txn, whatever range a total beside it covers, and those txns' ids, so each can be cited as the statement
 * line it is. "When did I start paying X" and "when did X end" are then one lookup.
 */
public record MerchantSeen(long firstTxnId, LocalDate firstDate, long lastTxnId, LocalDate lastDate) {
}
