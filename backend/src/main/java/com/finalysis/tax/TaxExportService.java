package com.finalysis.tax;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * One year's marked transactions as a CSV (docs/plans/phase-10.md §18.3): every txn the user marked tax deductible
 * with a {@code txn_date} in the year, oldest first, then the totals per type and for all types. The rows and the
 * totals are two queries in one REPEATABLE READ transaction, so they agree, and every sum and count is SQL's.
 *
 * <p>It is the user's own list, so nothing is left out of it: a marked transfer is in it too. Amounts are signed as
 * stored (negative is money out). The merchant column falls back to the statement's description for a txn without
 * a cleaned merchant. Local data to the user's own download: never logged, never sent to a model.
 */
@Service
public class TaxExportService {

    public static final int MIN_YEAR = 2000;
    public static final int MAX_YEAR = 2099;

    static final List<String> HEADER = List.of("Date", "Merchant", "Amount", "Account", "Type", "Note", "Statement");
    static final List<String> TOTALS_HEADER = List.of("Totals by type", "Transactions", "Amount");
    static final String ALL_TYPES = "All types";

    private final JdbcTemplate jdbc;

    public TaxExportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A type's (or every type's) marked txns of the year. */
    record Total(int count, BigDecimal amount) {
    }

    /**
     * @throws InvalidRequestException for a year outside {@value #MIN_YEAR} to {@value #MAX_YEAR}
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String csv(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new InvalidRequestException(List.of(new InvalidField("year",
                    "must be " + MIN_YEAR + " to " + MAX_YEAR)));
        }
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate next = from.plusYears(1);
        StringWriter out = new StringWriter();
        try (CSVPrinter csv = new CSVPrinter(out, CSVFormat.RFC4180)) {
            csv.printRecord(HEADER);
            jdbc.query("""
                    SELECT t.txn_date, coalesce(t.merchant, t.raw_description) AS merchant, t.amount,
                           a.name AS account, t.tax_type, t.tax_note, s.period_start, s.period_end, s.source_file_name
                    FROM txn t
                    JOIN account a ON a.id = t.account_id
                    JOIN statement s ON s.id = t.statement_id
                    WHERE t.tax_deductible AND t.txn_date >= ? AND t.txn_date < ?
                    ORDER BY t.txn_date, t.id""", rs -> {
                try {
                    csv.printRecord(rs.getObject("txn_date", LocalDate.class), text(rs.getString("merchant")),
                            rs.getBigDecimal("amount").toPlainString(), text(rs.getString("account")),
                            TaxType.valueOf(rs.getString("tax_type")).label(), text(rs.getString("tax_note")),
                            text(rs.getObject("period_start", LocalDate.class) + " to "
                                    + rs.getObject("period_end", LocalDate.class) + " ("
                                    + rs.getString("source_file_name") + ")"));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, from, next);

            Map<TaxType, Total> byType = new EnumMap<>(TaxType.class);
            Total[] all = {new Total(0, new BigDecimal("0.00"))};
            jdbc.query("""
                    SELECT t.tax_type, count(*) AS n, sum(t.amount) AS amount
                    FROM txn t
                    WHERE t.tax_deductible AND t.txn_date >= ? AND t.txn_date < ?
                    GROUP BY GROUPING SETS ((t.tax_type), ())""", rs -> {
                Total total = new Total(rs.getInt("n"), rs.getBigDecimal("amount"));
                String type = rs.getString("tax_type");
                if (type == null) {
                    if (total.amount() != null) { // the grand total's row exists even with no txn, its sum null
                        all[0] = total;
                    }
                } else {
                    byType.put(TaxType.valueOf(type), total);
                }
            }, from, next);
            csv.println();
            csv.printRecord(TOTALS_HEADER);
            for (Map.Entry<TaxType, Total> entry : byType.entrySet()) {
                csv.printRecord(entry.getKey().label(), entry.getValue().count(),
                        entry.getValue().amount().toPlainString());
            }
            csv.printRecord(ALL_TYPES, all[0].count(), all[0].amount().toPlainString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /**
     * A text cell as a spreadsheet will read it as text: statement text and notes are data, and a cell that starts
     * with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage return would be run as a formula. Such a
     * cell gets a leading apostrophe. Amounts are not text cells and keep their minus sign.
     */
    static String text(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }
}
