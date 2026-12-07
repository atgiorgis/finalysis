package com.finalysis.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.categorize.CategorizeRows;
import com.finalysis.categorize.MerchantCleaner;
import com.finalysis.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code GET /api/tax/export} (docs/plans/phase-10.md §18.3): the year's marked txns, oldest first, with their
 * account, type, note and statement, then the totals per type and for all types, summed in SQL; nothing of another
 * year and nothing unmarked; text a spreadsheet would run as a formula written as text. Synthetic rows only.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Transactional // each test's accounts and txns roll back
class TaxExportTest {

    private final MockMvc mockMvc;
    private final JdbcTemplate jdbc;
    private final CategorizeRows rows;
    private final TaxMarkService marks;

    TaxExportTest(MockMvc mockMvc, JdbcTemplate jdbc, MerchantCleaner cleaner, TaxMarkService marks) {
        this.mockMvc = mockMvc;
        this.jdbc = jdbc;
        this.rows = new CategorizeRows(jdbc, cleaner);
        this.marks = marks;
    }

    private MockHttpServletResponse export(int year) throws Exception {
        return mockMvc.perform(get("/api/tax/export").param("year", String.valueOf(year)))
                .andExpect(status().isOk()).andReturn().getResponse();
    }

    private static List<List<String>> records(MockHttpServletResponse response) throws Exception {
        return CSVFormat.RFC4180.parse(new java.io.StringReader(response.getContentAsString(StandardCharsets.UTF_8)))
                .getRecords().stream().map(CSVRecord::toList).toList();
    }

    @Test
    void theYearsMarkedTxnsWithTheirStatementThenTheTotalsPerType() throws Exception {
        rows.account("Tax Export Checking", "CHECKING", "7401");
        long clinic = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2025-03-02");
        long clinicAgain = rows.txn("QUORVEX CLINIC 4471", "-20.50", "2025-09-14");
        long donation = rows.txn("ZZYZX QUILLWORKS 4471", "-25.00", "2025-11-20");
        long refund = rows.txn("ZZYZX QUILLWORKS 4471", "5.00", "2025-12-01");
        long lastYear = rows.txn("QUORVEX CLINIC 4471", "-60.00", "2024-12-31");
        long nextYear = rows.txn("QUORVEX CLINIC 4471", "-61.00", "2026-01-01");
        rows.txn("QUORVEX HOLLOW", "-5.00", "2025-07-07"); // never marked
        marks.mark(clinic, TaxType.MEDICAL, "annual checkup, \"Dr. Q\"");
        marks.mark(clinicAgain, TaxType.MEDICAL, null);
        marks.mark(donation, TaxType.CHARITABLE_DONATION, null);
        marks.mark(refund, TaxType.CHARITABLE_DONATION, null);
        marks.mark(lastYear, TaxType.MEDICAL, null);
        marks.mark(nextYear, TaxType.MEDICAL, null);
        String statement = jdbc.queryForObject("SELECT period_start || ' to ' || period_end || ' (' "
                + "|| source_file_name || ')' FROM statement WHERE id = ?", String.class, rows.statementId());

        MockHttpServletResponse response = export(2025);

        assertThat(response.getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"tax-deductible-2025.csv\"");
        assertThat(records(response)).containsExactly(
                List.of("Date", "Merchant", "Amount", "Account", "Type", "Note", "Statement"),
                List.of("2025-03-02", "QUORVEX CLINIC", "-80.00", "Tax Export Checking", "Medical",
                        "annual checkup, \"Dr. Q\"", statement),
                List.of("2025-09-14", "QUORVEX CLINIC", "-20.50", "Tax Export Checking", "Medical", "", statement),
                List.of("2025-11-20", "ZZYZX QUILLWORKS", "-25.00", "Tax Export Checking", "Charitable donation", "",
                        statement),
                List.of("2025-12-01", "ZZYZX QUILLWORKS", "5.00", "Tax Export Checking", "Charitable donation", "",
                        statement),
                List.of(""),
                List.of("Totals by type", "Transactions", "Amount"),
                List.of("Charitable donation", "2", "-20.00"),
                List.of("Medical", "2", "-100.50"),
                List.of("All types", "4", "-120.50"));
    }

    @Test
    void aYearWithoutMarksIsTheHeaderAndAZeroTotal() throws Exception {
        rows.account("Tax Export Checking", "CHECKING", "7401");
        rows.txn("QUORVEX HOLLOW", "-5.00", "2025-07-07");

        assertThat(records(export(2025))).containsExactly(
                List.of("Date", "Merchant", "Amount", "Account", "Type", "Note", "Statement"),
                List.of(""),
                List.of("Totals by type", "Transactions", "Amount"),
                List.of("All types", "0", "0.00"));
    }

    @Test
    void textASpreadsheetWouldRunAsAFormulaIsWrittenAsTextAndAmountsKeepTheirSign() throws Exception {
        rows.account("=Tax Export", "CHECKING", "7401");
        long formula = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2025-03-02");
        marks.mark(formula, TaxType.OTHER, "=HYPERLINK(\"http://example.invalid\")");
        jdbc.update("UPDATE txn SET merchant = '+QUORVEX' WHERE id = ?", formula);

        List<String> row = records(export(2025)).get(1);

        assertThat(row.get(1)).isEqualTo("'+QUORVEX");
        assertThat(row.get(2)).as("an amount is a number, not text").isEqualTo("-80.00");
        assertThat(row.get(3)).isEqualTo("'=Tax Export");
        assertThat(row.get(5)).isEqualTo("'=HYPERLINK(\"http://example.invalid\")");
        assertThat(TaxExportService.text("-5")).isEqualTo("'-5");
        assertThat(TaxExportService.text("@x")).isEqualTo("'@x");
        assertThat(TaxExportService.text("plain = text")).isEqualTo("plain = text");
        assertThat(TaxExportService.text(null)).isNull();
    }

    @Test
    void aTxnWithoutAMerchantShowsItsDescriptionAndTheYearIsBounded() throws Exception {
        rows.account("Tax Export Checking", "CHECKING", "7401");
        long check = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2025-03-02");
        jdbc.update("UPDATE txn SET merchant = NULL WHERE id = ?", check);
        marks.mark(check, TaxType.MEDICAL, null);

        assertThat(records(export(2025)).get(1).get(1)).isEqualTo("QUORVEX CLINIC 4471");

        mockMvc.perform(get("/api/tax/export").param("year", "1999")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("year"));
        mockMvc.perform(get("/api/tax/export").param("year", "2100")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/tax/export")).andExpect(status().isBadRequest());
    }
}
