package com.finalysis.tax;

import com.finalysis.ingestion.StatementImported;
import com.finalysis.vault.VaultUnlocked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Applies the user's merchant rules to newly imported txns (docs/plans/phase-10.md §18.2), after merchant cleaning
 * has given them their merchant ({@code CategorizationListener}, order 20), and once more each time the database
 * opens, which catches up after a pass that failed. A failure never affects the import, which has committed: it is
 * logged with the statement id and the exception type only (SEC-10).
 */
@Component
class TaxMarkListener {

    /** After categorization's listener, whose first stage sets {@code txn.merchant}. */
    static final int AFTER_MERCHANT_CLEANING = 30;

    private static final Logger log = LoggerFactory.getLogger(TaxMarkListener.class);

    private final TaxMarkService marks;

    TaxMarkListener(TaxMarkService marks) {
        this.marks = marks;
    }

    @Order(AFTER_MERCHANT_CLEANING)
    @TransactionalEventListener // AFTER_COMMIT
    void onImported(StatementImported event) {
        try {
            int marked = marks.applyRulesToStatement(event.statementId());
            log.debug("Tax mark rules after the import of statement {}: {} marked", event.statementId(), marked);
        } catch (RuntimeException e) {
            log.error("Tax mark rules after the import of statement {} failed ({}); the import stands, and the next "
                    + "start catches up", event.statementId(), e.getClass().getName());
        }
    }

    @EventListener(VaultUnlocked.class)
    void onReady() {
        try {
            log.info("Tax mark rules at startup: {} marked", marks.applyRules());
        } catch (RuntimeException e) {
            log.error("Tax mark rules at startup failed ({}); they run again at the next start",
                    e.getClass().getName());
        }
    }
}
