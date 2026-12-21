package com.finalysis.transaction;

import com.finalysis.account.AccountType;
import com.finalysis.categorize.CategoryKind;
import com.finalysis.categorize.CategoryResponse;
import com.finalysis.categorize.CategorySource;
import com.finalysis.ingestion.SourceSection;
import com.finalysis.tax.TaxMarkSource;
import com.finalysis.tax.TaxType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads txns for the transaction API: plain SQL, read-only. Newest {@code txn_date} first, then newest id, so
 * pages are stable.
 */
@Component
class TransactionQuery {

    private static final String SELECT = """
            SELECT t.id, t.account_id, a.name AS account_name, a.type AS account_type, t.statement_id, t.txn_date,
                   t.post_date, t.amount, t.source_section, t.raw_description, t.merchant, t.counterparty,
                   t.category_id, c.name AS category_name, c.kind AS category_kind, c.parent_id AS category_parent_id,
                   t.category_source, t.category_rule_id, t.categorized_at, t.category_model, t.category_confidence,
                   t.category_prompt_version, t.ai_review_reason, t.is_transfer, t.transfer_excluded,
                   s.period_start, s.period_end, t.source_line_number, t.source_line_text,
                   t.tax_deductible, t.tax_type, t.tax_note, t.tax_source,
                   (SELECT count(*) FROM txn_receipt r WHERE r.txn_id = t.id) AS receipt_count
            FROM txn t
            JOIN account a ON a.id = t.account_id
            JOIN statement s ON s.id = t.statement_id
            LEFT JOIN category c ON c.id = t.category_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    TransactionQuery(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<TransactionResponse> find(long id) {
        return jdbc.query(SELECT + "WHERE t.id = :id", new MapSqlParameterSource("id", id), TransactionQuery::row)
                .stream().findFirst();
    }

    /** Call in one transaction, so the total and the page come from the same snapshot. */
    TransactionPage list(TransactionFilter filter) {
        return list(filter, null);
    }

    /**
     * @param ranked null, or the only txns to list, in the order to list them (a receipt search's matches, best
     *               first, docs/plans/phase-10.md §26.4); the other filters still apply
     */
    TransactionPage list(TransactionFilter filter, List<Long> ranked) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = where(filter, params);
        String order = "t.txn_date DESC, t.id DESC";
        if (ranked != null) {
            // ids this code got from the receipt search, as text: digits and commas
            params.addValue("ranked", ranked.stream().map(String::valueOf).collect(Collectors.joining(",")));
            where += (where.isEmpty() ? " WHERE " : " AND ") + "t.id = ANY(string_to_array(:ranked, ',')::bigint[])";
            order = "array_position(string_to_array(:ranked, ',')::bigint[], t.id)";
        }
        long total = jdbc.queryForObject("SELECT count(*) FROM txn t" + where, params, Long.class);
        params.addValue("limit", filter.size()).addValue("offset", (long) filter.page() * filter.size());
        List<TransactionResponse> items = jdbc.query(
                SELECT + where + " ORDER BY " + order + " LIMIT :limit OFFSET :offset", params,
                TransactionQuery::row);
        return new TransactionPage(items, filter.page(), filter.size(), total);
    }

    /**
     * The txns without a category, grouped by merchant: most txns first, then by name, the txns without a merchant as
     * one group (a null merchant). Call in one transaction, so the totals and the page come from the same snapshot.
     */
    UncategorizedMerchantsPage uncategorizedMerchants(int page, int size) {
        long merchants = jdbc.getJdbcOperations().queryForObject(
                "SELECT count(*) FROM (SELECT 1 FROM txn WHERE category_id IS NULL GROUP BY merchant) g", Long.class);
        long transactions = jdbc.getJdbcOperations().queryForObject(
                "SELECT count(*) FROM txn WHERE category_id IS NULL", Long.class);
        MapSqlParameterSource params = new MapSqlParameterSource("limit", size).addValue("offset", (long) page * size);
        List<UncategorizedMerchantsPage.Group> items = jdbc.query("""
                SELECT t.merchant, count(*) AS txns, min(t.txn_date) AS first_date, max(t.txn_date) AS last_date
                FROM txn t
                WHERE t.category_id IS NULL
                GROUP BY t.merchant
                ORDER BY count(*) DESC, t.merchant NULLS LAST
                LIMIT :limit OFFSET :offset""", params,
                (rs, rowNum) -> new UncategorizedMerchantsPage.Group(rs.getString("merchant"), rs.getLong("txns"),
                        rs.getObject("first_date", LocalDate.class), rs.getObject("last_date", LocalDate.class)));
        return new UncategorizedMerchantsPage(items, page, size, merchants, transactions);
    }

    private static String where(TransactionFilter filter, MapSqlParameterSource params) {
        List<String> conditions = new ArrayList<>();
        if (filter.accountId() != null) {
            conditions.add("t.account_id = :accountId");
            params.addValue("accountId", filter.accountId());
        }
        if (filter.statementId() != null) {
            conditions.add("t.statement_id = :statementId");
            params.addValue("statementId", filter.statementId());
        }
        if (filter.categoryId() != null) {
            conditions.add("t.category_id = :categoryId");
            params.addValue("categoryId", filter.categoryId());
        }
        if (filter.uncategorized() != null) {
            conditions.add(filter.uncategorized() ? "t.category_id IS NULL" : "t.category_id IS NOT NULL");
        }
        if (filter.source() != null) {
            conditions.add("t.category_source = :source");
            params.addValue("source", filter.source().name());
        }
        if (filter.isTransfer() != null) {
            conditions.add("t.is_transfer = :isTransfer");
            params.addValue("isTransfer", filter.isTransfer());
        }
        if (filter.from() != null) {
            conditions.add("t.txn_date >= :from");
            params.addValue("from", filter.from());
        }
        if (filter.to() != null) {
            conditions.add("t.txn_date <= :to");
            params.addValue("to", filter.to());
        }
        if (filter.merchant() != null) {
            conditions.add("t.merchant = :merchant");
            params.addValue("merchant", filter.merchant());
        }
        if (filter.noMerchant()) {
            conditions.add("t.merchant IS NULL");
        }
        if (filter.taxDeductible() != null) {
            conditions.add(filter.taxDeductible() ? "t.tax_deductible" : "NOT t.tax_deductible");
        }
        if (filter.taxType() != null) {
            conditions.add("t.tax_type = :taxType");
            params.addValue("taxType", filter.taxType().name());
        }
        if (filter.hasReceipt() != null) {
            conditions.add((filter.hasReceipt() ? "" : "NOT ")
                    + "EXISTS (SELECT 1 FROM txn_receipt r WHERE r.txn_id = t.id)");
        }
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    private static TransactionResponse row(ResultSet rs, int rowNum) throws SQLException {
        Long categoryId = rs.getObject("category_id", Long.class);
        CategoryResponse category = categoryId == null ? null : new CategoryResponse(categoryId,
                rs.getString("category_name"), CategoryKind.valueOf(rs.getString("category_kind")),
                rs.getObject("category_parent_id", Long.class));
        String source = rs.getString("category_source");
        String taxType = rs.getString("tax_type");
        String taxSource = rs.getString("tax_source");
        return new TransactionResponse(rs.getLong("id"), rs.getLong("account_id"), rs.getString("account_name"),
                AccountType.valueOf(rs.getString("account_type")), rs.getLong("statement_id"),
                rs.getObject("txn_date", LocalDate.class), rs.getObject("post_date", LocalDate.class),
                rs.getBigDecimal("amount"), SourceSection.valueOf(rs.getString("source_section")),
                rs.getString("raw_description"), rs.getString("merchant"), rs.getString("counterparty"), category,
                source == null ? null : CategorySource.valueOf(source), rs.getObject("category_rule_id", Long.class),
                rs.getObject("categorized_at", OffsetDateTime.class), rs.getString("category_model"),
                rs.getBigDecimal("category_confidence"), rs.getString("category_prompt_version"),
                rs.getString("ai_review_reason"), rs.getBoolean("is_transfer"), rs.getBoolean("transfer_excluded"),
                new TransactionResponse.Statement(rs.getLong("statement_id"),
                        rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class)),
                TransactionResponse.SourceLine.of(rs.getObject("source_line_number", Integer.class),
                        rs.getString("source_line_text")),
                rs.getBoolean("tax_deductible"), taxType == null ? null : TaxType.valueOf(taxType),
                rs.getString("tax_note"), taxSource == null ? null : TaxMarkSource.valueOf(taxSource),
                rs.getInt("receipt_count"), null);
    }
}
