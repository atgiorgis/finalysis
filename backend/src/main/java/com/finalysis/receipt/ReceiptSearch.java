package com.finalysis.receipt;

import com.finalysis.analytics.ReceiptFilter;
import com.finalysis.analytics.ReceiptSearchProperties;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The app's own search over receipt text (docs/plans/phase-10.md §26.4; ACC-03): the transactions whose receipts
 * match some words, best first, each with the line that matched. The only code outside {@link ReceiptTextService}
 * that reads a receipt's lines, and the only one that returns one; it serves the Transactions tab and nothing else.
 * Chat depends on nothing in this package, so no tool can call it.
 *
 * <p><b>Matching</b> is {@code receipt_matches()} (V32) at the app's floor: every word on some line, as a whole word
 * or a close spelling. <b>Ranking:</b> receipts that hold every word as a
 * whole word first, then by how close the best line is to the phrase, then the newest transaction. <b>The line
 * shown</b> is the one that holds the most of the words whole, then the closest. All of it in SQL.
 *
 * <p>Logs nothing: the words are the user's and the lines are a receipt's.
 */
@Component
public class ReceiptSearch {

    /** The most transactions a search returns: the page bounds what is shown, this bounds what is ranked. */
    public static final int MAX_MATCHES = 500;

    private static final String SQL = """
            WITH q AS (SELECT string_to_array(?, ' ') AS words, ?::text AS phrase, ?::real AS floor),
            matched AS (
                SELECT r.txn_id, r.id AS receipt_id,
                       NOT EXISTS (
                           SELECT 1 FROM unnest(q.words) AS w(word)
                           WHERE NOT EXISTS (
                               SELECT 1 FROM txn_receipt_line l
                               WHERE l.receipt_id = r.id
                                 AND to_tsvector('simple', l.line) @@ plainto_tsquery('simple', w.word))) AS whole,
                       best.line, best.score
                FROM txn_receipt r
                CROSS JOIN q
                CROSS JOIN LATERAL (
                    SELECT l.line, word_similarity(q.phrase, l.line) AS score
                    FROM txn_receipt_line l
                    WHERE l.receipt_id = r.id
                    ORDER BY (SELECT count(*) FROM unnest(q.words) AS w(word)
                              WHERE to_tsvector('simple', l.line) @@ plainto_tsquery('simple', w.word)) DESC,
                             word_similarity(q.phrase, l.line) DESC, l.line_no
                    LIMIT 1) best
                WHERE receipt_matches(r.id, q.words, q.phrase, q.floor)
            ),
            per_txn AS (
                SELECT DISTINCT ON (m.txn_id) m.txn_id, m.receipt_id, m.whole, m.line, m.score
                FROM matched m
                ORDER BY m.txn_id, m.whole DESC, m.score DESC, m.receipt_id
            )
            SELECT p.txn_id, p.receipt_id, p.whole, p.line
            FROM per_txn p JOIN txn t ON t.id = p.txn_id
            ORDER BY p.whole DESC, p.score DESC, t.txn_date DESC, t.id DESC
            LIMIT ?""";

    private final JdbcTemplate jdbc;
    private final ReceiptSearchProperties properties;

    ReceiptSearch(JdbcTemplate jdbc, ReceiptSearchProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    /**
     * One transaction found by a receipt of its own.
     *
     * @param line  the line of the receipt that matched, as read from it. For the user's screen only
     * @param whole whether the receipt holds every word as a whole word; false: found by a close spelling
     */
    public record Match(long txnId, long receiptId, String line, boolean whole) {

        /** Never the line. */
        @Override
        public String toString() {
            return "Match[txn " + txnId + ", receipt " + receiptId + ", whole=" + whole + "]";
        }
    }

    /**
     * The transactions whose receipts match, best first, at most {@value #MAX_MATCHES}; one row per transaction,
     * by its best receipt. Empty for a search without a letter or a digit.
     */
    @Transactional(readOnly = true)
    public List<Match> find(String typed) {
        List<String> words = ReceiptFilter.wordsOf(typed);
        if (words.isEmpty()) {
            return List.of();
        }
        String phrase = String.join(" ", words);
        return jdbc.query(SQL, (rs, n) -> new Match(rs.getLong("txn_id"), rs.getLong("receipt_id"),
                rs.getString("line"), rs.getBoolean("whole")), phrase, phrase, properties.appFloor(), MAX_MATCHES);
    }
}
