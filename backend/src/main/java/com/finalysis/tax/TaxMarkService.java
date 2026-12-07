package com.finalysis.tax;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import com.finalysis.api.NotFoundException;
import com.finalysis.categorize.MerchantCleaner;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tax-deductible mark (docs/plans/phase-10.md §18.2; ACC-02): the only writer of a txn's {@code tax_*} columns
 * and of {@code tax_mark_rule}. User actions over the API only; chatbot tools never call these (SEC-03). The mark is
 * the user's own judgment: nothing here decides what is deductible, and nothing marks a txn but a call the user made
 * or the merchant rule such a call created.
 *
 * <p>A txn's state has a source, as its category has: {@code USER} when the user set or cleared the mark on that
 * txn, {@code RULE} when the merchant's rule marked it, null when nothing ever touched it. A rule marks only txns
 * the user has not set one by one, so a txn the user unmarked under a rule stays unmarked.
 *
 * <p>SQL only. The merchant, the note and the type are never logged.
 */
@Service
public class TaxMarkService {

    /** The longest note, in characters ({@code ck_txn_tax_note}). */
    public static final int MAX_NOTE = 200;

    private final JdbcTemplate jdbc;

    public TaxMarkService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A transfer between the user's own accounts is not spending, so it can't be marked (docs/plans/phase-10.md
     * §20.6): a txn on a transfer link, or in a Transfer category and not marked "not a transfer". The buckets
     * {@code LINKED_TRANSFER} and {@code UNLINKED_TRANSFER} of the analytics, said over a txn {@code t}.
     */
    static final String IS_TRANSFER = """
            (t.is_transfer OR (NOT t.transfer_excluded AND EXISTS (
                SELECT 1 FROM category c WHERE c.id = t.category_id AND c.kind = 'TRANSFER')))""";

    /** The txn is a transfer between the user's own accounts. */
    public static final class TransferNotDeductibleException extends RuntimeException {
        TransferNotDeductibleException() {
            super("A transfer between your own accounts can't be marked tax deductible. If it isn't a transfer, "
                    + "mark it \"not a transfer\" first.", null, false, false);
        }
    }

    /** What "mark all from this merchant" did to the merchant's rule. */
    public enum RuleAction { CREATED, UPDATED, UNCHANGED }

    /**
     * What marking a merchant changed.
     *
     * @param merchant  normalized, as stored
     * @param marked    its txns the rule now marks (newly marked, or marked by the rule before)
     * @param keptYours its txns the user set one by one, left as they are
     * @param transfersSkipped its txns that are transfers between the user's own accounts, never marked
     */
    public record MerchantMark(String merchant, TaxType taxType, long ruleId, RuleAction ruleAction, int marked,
                               int keptYours, int transfersSkipped) {
    }

    /**
     * What removing a merchant's rule changed.
     *
     * @param ruleRemoved false when the merchant had no rule; nothing changed then
     * @param unmarked    the txns the rule had marked, now unmarked
     * @param keptYours   its txns the user marked one by one, still marked
     */
    public record MerchantUnmark(String merchant, boolean ruleRemoved, int unmarked, int keptYours) {
    }

    /**
     * Marks one txn, by the user: it keeps this mark whatever a merchant rule says.
     *
     * @throws NotFoundException              for an unknown txn
     * @throws InvalidRequestException        for a note over {@value #MAX_NOTE} characters
     * @throws TransferNotDeductibleException for a transfer between the user's own accounts
     */
    @Transactional
    public void mark(long txnId, TaxType type, String note) {
        String kept = note(note);
        List<Boolean> transfer = jdbc.queryForList("SELECT " + IS_TRANSFER + " FROM txn t WHERE t.id = ? FOR UPDATE",
                Boolean.class, txnId);
        if (transfer.isEmpty()) {
            throw new NotFoundException("Transaction", txnId);
        }
        if (transfer.getFirst()) {
            throw new TransferNotDeductibleException();
        }
        jdbc.update("""
                UPDATE txn
                SET tax_deductible = true, tax_type = ?, tax_note = ?, tax_source = 'USER', tax_rule_id = NULL
                WHERE id = ?""", type.name(), kept, txnId);
    }

    /**
     * Unmarks one txn. Under a rule for its merchant the txn is remembered as the user's exception ({@code USER}),
     * so the rule does not mark it again; without one it is as if never touched.
     *
     * @throws NotFoundException for an unknown txn
     */
    @Transactional
    public void unmark(long txnId) {
        int updated = jdbc.update("""
                UPDATE txn t
                SET tax_deductible = false, tax_type = NULL, tax_note = NULL, tax_rule_id = NULL,
                    tax_source = CASE WHEN EXISTS (SELECT 1 FROM tax_mark_rule r WHERE r.merchant = t.merchant)
                                      THEN 'USER' END
                WHERE t.id = ?""", txnId);
        if (updated == 0) {
            throw new NotFoundException("Transaction", txnId);
        }
    }

    /**
     * Marks every txn of a merchant and makes the rule that marks its later ones (the merchant mechanism of
     * §16.1, with a rule of its own kind): one rule per merchant, both directions, so a refund from a marked
     * merchant is marked like its purchases. Txns the user set one by one keep their state, and transfers between
     * the user's own accounts are skipped.
     *
     * @throws InvalidRequestException for a merchant no txn has, or a note over {@value #MAX_NOTE} characters
     */
    @Transactional
    public MerchantMark markMerchant(String merchant, TaxType type, String note) {
        String normalized = MerchantCleaner.normalize(merchant);
        String kept = note(note);
        Integer txns = jdbc.queryForObject("SELECT count(*) FROM txn WHERE merchant = ?", Integer.class, normalized);
        if (normalized.isEmpty() || txns == null || txns == 0) {
            throw new InvalidRequestException(List.of(new InvalidField("merchant", "has no transactions")));
        }
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, tax_type, tax_note FROM tax_mark_rule WHERE merchant = ? FOR UPDATE", normalized);
        long ruleId;
        RuleAction action;
        if (existing.isEmpty()) {
            ruleId = jdbc.queryForObject("""
                    INSERT INTO tax_mark_rule (merchant, tax_type, tax_note) VALUES (?, ?, ?) RETURNING id""",
                    Long.class, normalized, type.name(), kept);
            action = RuleAction.CREATED;
        } else {
            Map<String, Object> rule = existing.getFirst();
            ruleId = ((Number) rule.get("id")).longValue();
            if (type.name().equals(rule.get("tax_type")) && java.util.Objects.equals(kept, rule.get("tax_note"))) {
                action = RuleAction.UNCHANGED;
            } else {
                jdbc.update("UPDATE tax_mark_rule SET tax_type = ?, tax_note = ?, updated_at = now() WHERE id = ?",
                        type.name(), kept, ruleId);
                action = RuleAction.UPDATED;
            }
        }
        int marked = jdbc.update("""
                UPDATE txn t
                SET tax_deductible = true, tax_type = ?, tax_note = ?, tax_source = 'RULE', tax_rule_id = ?
                WHERE t.merchant = ? AND (t.tax_source IS NULL OR t.tax_source = 'RULE') AND NOT\s""" + IS_TRANSFER,
                type.name(), kept, ruleId, normalized);
        int transfers = jdbc.queryForObject("SELECT count(*) FROM txn t WHERE t.merchant = ? "
                + "AND (t.tax_source IS NULL OR t.tax_source = 'RULE') AND " + IS_TRANSFER, Integer.class, normalized);
        return new MerchantMark(normalized, type, ruleId, action, marked, txns - marked - transfers, transfers);
    }

    /**
     * The undo of {@link #markMerchant}: deletes the merchant's rule and unmarks the txns it marked. Txns the user
     * marked one by one stay marked; ones the user had unmarked under the rule are no longer exceptions to anything.
     */
    @Transactional
    public MerchantUnmark unmarkMerchant(String merchant) {
        String normalized = MerchantCleaner.normalize(merchant);
        List<Long> rule = jdbc.queryForList("SELECT id FROM tax_mark_rule WHERE merchant = ? FOR UPDATE", Long.class,
                normalized);
        int keptYours = jdbc.queryForObject(
                "SELECT count(*) FROM txn WHERE merchant = ? AND tax_deductible AND tax_source = 'USER'",
                Integer.class, normalized);
        if (rule.isEmpty()) {
            return new MerchantUnmark(normalized, false, 0, keptYours);
        }
        int unmarked = jdbc.update("""
                UPDATE txn
                SET tax_deductible = false, tax_type = NULL, tax_note = NULL, tax_source = NULL, tax_rule_id = NULL
                WHERE tax_rule_id = ?""", rule.getFirst());
        jdbc.update("UPDATE txn SET tax_source = NULL WHERE merchant = ? AND tax_source = 'USER' AND NOT tax_deductible",
                normalized);
        jdbc.update("DELETE FROM tax_mark_rule WHERE id = ?", rule.getFirst());
        return new MerchantUnmark(normalized, true, unmarked, keptYours);
    }

    /**
     * Marks a newly imported statement's txns whose merchant has a rule (§18.2). In its own transaction: it runs
     * after the import has committed.
     *
     * @return how many txns were marked
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int applyRulesToStatement(long statementId) {
        return jdbc.update(APPLY + " AND t.statement_id = ?", statementId);
    }

    /** The same over every txn: the catch-up when the database opens. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int applyRules() {
        return jdbc.update(APPLY);
    }

    /** Only txns nothing has touched, and never a transfer: never one the user marked or unmarked. */
    private static final String APPLY = """
            UPDATE txn t
            SET tax_deductible = true, tax_type = r.tax_type, tax_note = r.tax_note, tax_source = 'RULE',
                tax_rule_id = r.id
            FROM tax_mark_rule r
            WHERE t.merchant = r.merchant AND t.tax_source IS NULL AND NOT\s""" + IS_TRANSFER;

    /** The note as stored: trimmed, null when blank. */
    private static String note(String note) {
        String kept = note == null || note.isBlank() ? null : note.strip();
        if (kept != null && kept.length() > MAX_NOTE) {
            throw new InvalidRequestException(List.of(new InvalidField("note",
                    "must be at most " + MAX_NOTE + " characters")));
        }
        return kept;
    }
}
