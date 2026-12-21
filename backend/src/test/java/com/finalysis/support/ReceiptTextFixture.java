package com.finalysis.support;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Receipts and their text, written straight into the database (docs/plans/phase-10.md §26.4): rows only, no file
 * and no reading, so no test of search starts the text recognition. Made-up receipts, never a real one.
 *
 * <p>{@link #SAMPLE} is the fixed set the chat evaluation's loaders put on the sample data (both editions: the rows
 * are in edition 1, which is edition 2's last six months). It is the one source for the loader ({@link #apply}) and
 * for the dev set's expected figures ({@code ChatQuestionSetsTest} reads which marked rows have no receipt from it,
 * independently of chat code).
 */
public final class ReceiptTextFixture {

    /**
     * A receipt on the one money-out row of a day whose description starts with these words.
     *
     * @param lines the text read from it, line by line; empty: a receipt on which no text was found
     */
    public record Receipt(String description, LocalDate date, List<String> lines) {

        public boolean isOn(String rowDescription, LocalDate rowDate, BigDecimal amount) {
            return amount.signum() < 0 && rowDate.equals(date) && rowDescription.startsWith(description);
        }
    }

    /**
     * Five receipts. An appliance bought at an electronics shop, its item abbreviated as a till prints it; a
     * grocery receipt; and, on the six pharmacy rows the loader marks tax deductible ({@link TaxMarkFixture}), three
     * receipts (one of them with no readable text), which leaves three marked rows without a receipt: 2026-07-10,
     * 2026-08-04 and 2026-09-16, 109.21 together.
     */
    public static final List<Receipt> SAMPLE = List.of(
            new Receipt("BEST BUY", LocalDate.of(2026, 8, 22),
                    List.of("BEST BUY 00012345", "BOSCH DISHWASHR 24IN SS", "INSTALL KIT", "TOTAL 899.99")),
            new Receipt("TRADER JOE S", LocalDate.of(2026, 4, 4),
                    List.of("TRADER JOE S 662", "OAT MILK 1L", "SOURDOUGH LOAF", "AA BATTERIES 8PK", "TOTAL 66.94")),
            new Receipt("CVS/PHARMACY", LocalDate.of(2026, 4, 16),
                    List.of("CVS PHARMACY 04512", "RX COPAY", "VITAMIN D3", "TOTAL 13.54")),
            new Receipt("CVS/PHARMACY", LocalDate.of(2026, 5, 10), List.of()),
            new Receipt("CVS/PHARMACY", LocalDate.of(2026, 6, 19),
                    List.of("CVS PHARMACY 04512", "BANDAGES 20CT", "TOTAL 25.95")));

    /** Words that are on {@link #SAMPLE}'s receipts and in no description of the sample data. */
    public static final List<String> SAMPLE_CANARIES = List.of("DISHWASHR", "BOSCH", "INSTALL KIT", "OAT MILK",
            "SOURDOUGH", "BATTERIES", "RX COPAY", "VITAMIN", "BANDAGES");

    private ReceiptTextFixture() {
    }

    /** The receipts of a chat evaluation dataset; none for a dataset that isn't the sample data. */
    public static List<Receipt> receipts(String dataset) {
        return dataset.equals("SAMPLE") || dataset.equals("SAMPLE_V2") ? SAMPLE : List.of();
    }

    /**
     * Puts each receipt on its row.
     *
     * @return how many receipts were attached; a receipt whose row isn't there, or is there twice, is not attached
     */
    public static int apply(JdbcTemplate jdbc, List<Receipt> receipts) {
        int attached = 0;
        for (Receipt receipt : receipts) {
            List<Long> txns = jdbc.queryForList("""
                    SELECT id FROM txn
                    WHERE amount < 0 AND txn_date = ? AND starts_with(raw_description, ?)""", Long.class,
                    receipt.date(), receipt.description());
            if (txns.size() == 1) {
                attach(jdbc, txns.getFirst(), receipt.lines());
                attached++;
            }
        }
        return attached;
    }

    /**
     * One receipt on a transaction, as the app leaves it once its text is read: the receipt's row, its text, and
     * its lines. No file: nothing here opens one.
     *
     * @return the receipt's id
     */
    public static long attach(JdbcTemplate jdbc, long txnId, List<String> lines) {
        Long id = jdbc.queryForObject("""
                INSERT INTO txn_receipt (txn_id, stored_name, original_name, kind, size_bytes, sha256)
                VALUES (?, md5(random()::text || clock_timestamp()::text) || '.jpg', 'receipt.jpg', 'JPEG', 1,
                        repeat('0', 64))
                RETURNING id""", Long.class, txnId);
        if (lines.isEmpty()) {
            jdbc.update("""
                    INSERT INTO txn_receipt_text (receipt_id, state, reader, read_at)
                    VALUES (?, 'NO_TEXT', 'fixture', now())""", id);
            return id;
        }
        jdbc.update("""
                INSERT INTO txn_receipt_text (receipt_id, state, text, reader, read_at)
                VALUES (?, 'READ', ?, 'fixture', now())""", id, String.join("\n", lines));
        for (int i = 0; i < lines.size(); i++) {
            jdbc.update("INSERT INTO txn_receipt_line (receipt_id, line_no, line) VALUES (?, ?, ?)", id, i + 1,
                    lines.get(i));
        }
        return id;
    }
}
