package com.finalysis.ingestion;

/**
 * Deleting the statement would lose what can't be imported again (docs/plans/phase-10.md §20.6): tax marks the user
 * set one by one on its txns, and receipts attached to them. Nothing was deleted; the same request with
 * {@code confirmLoss=true} deletes.
 */
public class StatementDeleteNeedsConfirmationException extends RuntimeException {

    private final long taxMarksSetByYou;
    private final long receipts;

    StatementDeleteNeedsConfirmationException(long taxMarksSetByYou, long receipts) {
        super("Deleting this statement also deletes tax marks you set on its transactions, or receipts attached to "
                + "them, for good. Nothing was deleted; confirm to delete.", null, false, false);
        this.taxMarksSetByYou = taxMarksSetByYou;
        this.receipts = receipts;
    }

    /** The statement's txns the user marked tax deductible one by one. */
    public long taxMarksSetByYou() {
        return taxMarksSetByYou;
    }

    /** The receipts attached to the statement's txns. */
    public long receipts() {
        return receipts;
    }
}
