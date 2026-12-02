package com.finalysis.categorize.eval;

import com.finalysis.categorize.eval.Edition2Scoring.Row;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reads every imported transaction of edition 2 beside the category the generator's key gives it. A transaction is
 * found in the key by its account, date, description and amount; rows that share all four share their category. The
 * key is read here and nowhere written, so the database holds no label.
 */
final class Edition2Rows {

    private Edition2Rows() {
    }

    /**
     * @param accounts account ids by the key's slugs
     * @param key      the answer key: file, account, date, description, amount, category, transfer, anomaly
     */
    static List<Row> read(JdbcTemplate jdbc, Map<String, Long> accounts, List<String[]> key) {
        Map<Long, String> slugs = new HashMap<>();
        accounts.forEach((slug, id) -> slugs.put(id, slug));
        Map<String, Deque<String>> expected = new HashMap<>();
        for (String[] c : key) {
            expected.computeIfAbsent(c[1] + "|" + c[2] + "|" + c[3] + "|" + c[4], k -> new ArrayDeque<>()).add(c[5]);
        }
        List<Row> rows = new ArrayList<>();
        jdbc.query("""
                SELECT t.account_id, t.txn_date, t.raw_description, t.amount, t.merchant, c.name, t.category_source,
                       t.ai_review_reason, t.is_transfer
                FROM txn t LEFT JOIN category c ON c.id = t.category_id
                ORDER BY t.id""", rs -> {
            String id = slugs.get(rs.getLong("account_id")) + "|" + rs.getString("txn_date") + "|"
                    + rs.getString("raw_description") + "|" + rs.getBigDecimal("amount").toPlainString();
            Deque<String> categories = expected.get(id);
            if (categories == null || categories.isEmpty()) {
                throw new IllegalStateException("no answer-key row for " + id);
            }
            String merchant = rs.getString("merchant");
            rows.add(new Row(merchant != null ? merchant : rs.getString("raw_description"),
                    rs.getBigDecimal("amount").signum() < 0, categories.poll(), rs.getString("name"),
                    rs.getString("category_source"), rs.getString("ai_review_reason"), rs.getBoolean("is_transfer")));
        });
        if (rows.size() != key.size()) {
            throw new IllegalStateException(rows.size() + " transactions imported, the key has " + key.size());
        }
        return rows;
    }
}
