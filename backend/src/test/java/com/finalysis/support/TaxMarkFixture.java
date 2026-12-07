package com.finalysis.support;

import com.finalysis.tax.TaxType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The tax-deductible marks the chat evaluation's loaders set (docs/plans/phase-10.md §18.6): the sample data has no
 * marks, so a small, fixed list stands for the ones a user would make. Each entry marks the money-out rows whose
 * description starts with its words, in its years, as the user's own ({@code USER}). The sample data has no charity,
 * so the charitable marks sit on a bookshop: a mark is whatever the user says it is.
 *
 * <p>The list is the one source for the loader ({@link #apply}) and for the dev set's expected figures
 * ({@link #marks}, which {@code ChatQuestionSetsTest} sums from the answer keys, independently of chat code).
 */
public final class TaxMarkFixture {

    /**
     * @param description the first words of the rows' description, as the statement has them
     * @param note        the user's note on each of them, or null; never sent to a model
     */
    public record Mark(String description, int fromYear, int toYear, TaxType type, String note) {

        /** Whether this entry marks a row. */
        public boolean marks(String rowDescription, LocalDate date, BigDecimal amount) {
            return amount.signum() < 0 && rowDescription.startsWith(description) && date.getYear() >= fromYear
                    && date.getYear() <= toYear;
        }
    }

    /** Edition 1, the committed six months of 2026: six pharmacy rows, 175.85. */
    public static final List<Mark> EDITION_1 = List.of(
            new Mark("CVS/PHARMACY", 2026, 2026, TaxType.MEDICAL, null));

    /** How many rows {@link #EDITION_1} marks. */
    public static final int EDITION_1_ROWS = 6;

    /**
     * Edition 2, the generated ten years: edition 1's marks (its last six months are edition 1), and marks in 2022 to
     * 2024. Per year: 2022, 1 medical (72.25) and 5 charitable (142.99); 2023, 2 medical (154.39) and 11 taxes paid
     * (659.58); 2024, 4 medical (289.58) and 5 taxes paid (330.76).
     */
    public static final List<Mark> EDITION_2 = Stream.concat(EDITION_1.stream(), Stream.of(
            new Mark("HILLTOP MEDICAL GROUP", 2022, 2024, TaxType.MEDICAL, "FSA NOTE: ask Dana for the receipt"),
            new Mark("NC DIVISION OF MOTOR VEHICLES", 2023, 2024, TaxType.TAXES_PAID, null),
            new Mark("LARKSPUR BOOKS", 2022, 2022, TaxType.CHARITABLE_DONATION, null))).toList();

    /** How many rows {@link #EDITION_2} marks. */
    public static final int EDITION_2_ROWS = 34;

    private TaxMarkFixture() {
    }

    /** The marks of a chat evaluation dataset; none for a dataset that isn't the sample data. */
    public static List<Mark> marks(String dataset) {
        return switch (dataset) {
            case "SAMPLE" -> EDITION_1;
            case "SAMPLE_V2" -> EDITION_2;
            default -> List.of();
        };
    }

    /**
     * Marks the imported rows, as a user who marked each one would have.
     *
     * @return how many rows were marked
     */
    public static int apply(JdbcTemplate jdbc, List<Mark> marks) {
        int marked = 0;
        for (Mark mark : marks) {
            marked += jdbc.update("""
                    UPDATE txn
                    SET tax_deductible = true, tax_type = ?, tax_note = ?, tax_source = 'USER'
                    WHERE amount < 0 AND starts_with(raw_description, ?) AND txn_date >= ? AND txn_date < ?""",
                    mark.type().name(), mark.note(), mark.description(), LocalDate.of(mark.fromYear(), 1, 1),
                    LocalDate.of(mark.toYear() + 1, 1, 1));
        }
        return marked;
    }
}
