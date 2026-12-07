package com.finalysis.tax;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.finalysis.receipt.ReceiptService;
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
 * <p>With {@code format=zip} ({@link #bundle}) the CSV gains a column naming each row's receipt files, and the files
 * come with it (Phase 10 step 10-13b).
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

    static final String RECEIPTS_COLUMN = "Receipts";
    static final String RECEIPTS_FOLDER = "receipts/";

    private final JdbcTemplate jdbc;
    private final ReceiptService receipts;

    public TaxExportService(JdbcTemplate jdbc, ReceiptService receipts) {
        this.jdbc = jdbc;
        this.receipts = receipts;
    }

    /**
     * The year's export with its receipts (docs/plans/phase-10.md §20.4): the CSV, with one more column naming each
     * row's receipt files, and those files, each under the name the column gives it.
     *
     * @param csv   the CSV's text
     * @param files the receipt files, in the CSV's order
     */
    public record Bundle(String csv, List<BundledFile> files) {
    }

    /** @param name the entry's name in the ZIP, {@code receipts/<date>_<merchant>_<amount>.<ext>} */
    public record BundledFile(String name, Path path) {
    }

    /**
     * The CSV and the receipt files of the year's marked txns, read in one snapshot. Each file is named by its
     * txn's date, merchant and amount; a second file of the same name gets {@code _2}. The merchant is reduced to
     * letters, digits and hyphens: statement text never becomes a path.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Bundle bundle(int year) {
        checkYear(year);
        Map<Long, String> stems = new HashMap<>();
        jdbc.query("""
                SELECT t.id, t.txn_date, coalesce(t.merchant, t.raw_description) AS merchant, t.amount
                FROM txn t
                WHERE t.tax_deductible AND t.txn_date >= make_date(?, 1, 1) AND t.txn_date < make_date(?, 1, 1)""",
                rs -> {
                    stems.put(rs.getLong("id"), rs.getObject("txn_date", LocalDate.class) + "_"
                            + slug(rs.getString("merchant")) + "_" + rs.getBigDecimal("amount").abs().toPlainString());
                }, year, year + 1);
        Map<Long, List<String>> names = new HashMap<>();
        Map<String, Integer> used = new HashMap<>();
        List<BundledFile> files = new ArrayList<>();
        for (ReceiptService.ExportFile file : receipts.markedIn(year)) {
            String stem = stems.get(file.txnId());
            if (stem == null) {
                continue; // marked after the snapshot's rows were read: not in this export's CSV either
            }
            int n = used.merge(stem, 1, Integer::sum);
            String name = stem + (n == 1 ? "" : "_" + n) + "." + file.kind().extension();
            names.computeIfAbsent(file.txnId(), id -> new ArrayList<>()).add(name);
            files.add(new BundledFile(RECEIPTS_FOLDER + name, file.path()));
        }
        return new Bundle(csv(year, names), files);
    }

    /** A merchant as part of a file name: upper-case letters and digits, everything else a hyphen, 40 at most. */
    static String slug(String merchant) {
        String slug = merchant == null ? "" : merchant.toUpperCase(java.util.Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "-").replaceAll("^-+|-+$", "");
        slug = slug.length() > 40 ? slug.substring(0, 40).replaceAll("-+$", "") : slug;
        return slug.isEmpty() ? "TRANSACTION" : slug;
    }

    /** A type's (or every type's) marked txns of the year. */
    record Total(int count, BigDecimal amount) {
    }

    /**
     * @throws InvalidRequestException for a year outside {@value #MIN_YEAR} to {@value #MAX_YEAR}
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String csv(int year) {
        checkYear(year);
        return csv(year, null);
    }

    private static void checkYear(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new InvalidRequestException(List.of(new InvalidField("year",
                    "must be " + MIN_YEAR + " to " + MAX_YEAR)));
        }
    }

    /** @param receiptNames each txn's receipt file names, for the ZIP's extra column; null for the plain CSV */
    private String csv(int year, Map<Long, List<String>> receiptNames) {
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate next = from.plusYears(1);
        StringWriter out = new StringWriter();
        try (CSVPrinter csv = new CSVPrinter(out, CSVFormat.RFC4180)) {
            List<String> header = new ArrayList<>(HEADER);
            if (receiptNames != null) {
                header.add(RECEIPTS_COLUMN);
            }
            csv.printRecord(header);
            jdbc.query("""
                    SELECT t.id, t.txn_date, coalesce(t.merchant, t.raw_description) AS merchant, t.amount,
                           a.name AS account, t.tax_type, t.tax_note, s.period_start, s.period_end, s.source_file_name
                    FROM txn t
                    JOIN account a ON a.id = t.account_id
                    JOIN statement s ON s.id = t.statement_id
                    WHERE t.tax_deductible AND t.txn_date >= ? AND t.txn_date < ?
                    ORDER BY t.txn_date, t.id""", rs -> {
                try {
                    List<Object> record = new ArrayList<>(List.of(rs.getObject("txn_date", LocalDate.class).toString()));
                    record.add(text(rs.getString("merchant")));
                    record.add(rs.getBigDecimal("amount").toPlainString());
                    record.add(text(rs.getString("account")));
                    record.add(TaxType.valueOf(rs.getString("tax_type")).label());
                    record.add(text(rs.getString("tax_note")));
                    record.add(text(rs.getObject("period_start", LocalDate.class) + " to "
                            + rs.getObject("period_end", LocalDate.class) + " ("
                            + rs.getString("source_file_name") + ")"));
                    if (receiptNames != null) {
                        record.add(String.join("; ", receiptNames.getOrDefault(rs.getLong("id"), List.of())));
                    }
                    csv.printRecord(record);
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
