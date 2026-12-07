package com.finalysis.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The merchant rule on real imports (docs/plans/phase-10.md §18.1, §18.2): an import marks nothing by itself; after
 * "mark all from this merchant", a later import's rows of that merchant are marked, and only those; a row the user
 * unmarked stays unmarked when the rules run again; and V27's constraints on a committed row. Imports commit for real, as in production; every row and rule is
 * removed after each test. The sample data's card statements, synthetic.
 */
@IntegrationTest
@AutoConfigureMockMvc
class TaxMarkImportTest {

    private static final String APRIL = "ofx/apex-visa_2026-04.qfx";
    private static final String MAY = "ofx/apex-visa_2026-05.qfx";
    private static final String JULY = "ofx/apex-visa_2026-07.qfx";
    private static final String PHARMACY = "CVS/PHARMACY";

    private final ImportTestSupport support;
    private final JdbcTemplate jdbc;
    private final TaxMarkService marks;
    private final TaxMarkListener listener;

    TaxMarkImportTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, TaxMarkService marks,
                      TaxMarkListener listener) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.jdbc = jdbc;
        this.marks = marks;
        this.listener = listener;
    }

    @AfterEach
    void cleanUp() {
        support.deleteCreatedAccounts();
        jdbc.update("DELETE FROM tax_mark_rule");
    }

    private void upload(long account, String file) throws Exception {
        support.upload(account, file.substring(4), ImportTestSupport.sample(file)).andExpect(status().isCreated());
    }

    private List<String> marked(long account) {
        return jdbc.queryForList("""
                SELECT txn_date || ' ' || merchant || ' ' || tax_type || ' ' || tax_source
                FROM txn WHERE account_id = ? AND tax_deductible ORDER BY txn_date, id""", String.class, account);
    }

    @Test
    void anImportMarksNothingUntilTheUserMakesARuleAndThenALaterImportFollowsIt() throws Exception {
        long card = support.account(AccountType.CREDIT_CARD, "2001");
        upload(card, MAY); // the statement of April 15 to May 14: two pharmacy rows
        assertThat(support.count("SELECT count(*) FROM txn WHERE account_id = ?", card)).isPositive();
        assertThat(support.count("SELECT count(*) FROM txn WHERE tax_deductible OR tax_type IS NOT NULL "
                + "OR tax_note IS NOT NULL OR tax_source IS NOT NULL")).as("nothing is marked by an import").isZero();

        TaxMarkService.MerchantMark made = marks.markMerchant(PHARMACY, TaxType.MEDICAL, null);
        assertThat(made.marked()).isEqualTo(2);
        assertThat(marked(card)).containsExactly("2026-04-16 CVS/PHARMACY MEDICAL RULE",
                "2026-05-10 CVS/PHARMACY MEDICAL RULE");

        upload(card, JULY); // June 15 to July 14: two more

        assertThat(marked(card)).as("the later import's pharmacy rows follow the rule, and nothing else is marked")
                .containsExactly("2026-04-16 CVS/PHARMACY MEDICAL RULE", "2026-05-10 CVS/PHARMACY MEDICAL RULE",
                        "2026-06-19 CVS/PHARMACY MEDICAL RULE", "2026-07-10 CVS/PHARMACY MEDICAL RULE");
        assertThat(support.count("SELECT count(*) FROM txn WHERE account_id = ? AND NOT tax_deductible "
                + "AND tax_source IS NOT NULL", card)).as("no other row was touched").isZero();
    }

    /** The constraints of V27, on a committed row: each statement fails on its own. */
    @Test
    void theDatabaseRefusesAMarkWithoutATypeATypeOrNoteWithoutAMarkAndAnUnknownTypeOrSource() throws Exception {
        long card = support.account(AccountType.CREDIT_CARD, "2001");
        upload(card, APRIL);
        long txn = jdbc.queryForObject("SELECT min(id) FROM txn WHERE account_id = ?", Long.class, card);

        for (String set : List.of(
                "tax_deductible = true, tax_source = 'USER'",
                "tax_type = 'MEDICAL'",
                "tax_note = 'a note'",
                "tax_deductible = true, tax_type = 'DEDUCTIBLE', tax_source = 'USER'",
                "tax_deductible = true, tax_type = 'MEDICAL'",
                "tax_deductible = true, tax_type = 'MEDICAL', tax_source = 'AI'",
                "tax_deductible = true, tax_type = 'MEDICAL', tax_source = 'RULE'",
                "tax_deductible = true, tax_type = 'MEDICAL', tax_source = 'USER', tax_note = ''",
                "tax_source = 'RULE'")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE txn SET " + set + " WHERE id = ?", txn)).as(set)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(jdbc.update("UPDATE txn SET tax_deductible = true, tax_type = 'MEDICAL', tax_source = 'USER', "
                + "tax_note = 'a note' WHERE id = ?", txn)).as("a whole mark is accepted").isEqualTo(1);
    }

    @Test
    void theRulesNeverMarkATxnTheUserUnmarkedAndTheStartupPassCatchesUp() throws Exception {
        long card = support.account(AccountType.CREDIT_CARD, "2001");
        upload(card, APRIL);
        upload(card, MAY);
        marks.markMerchant(PHARMACY, TaxType.MEDICAL, null);
        long april = jdbc.queryForObject("SELECT id FROM txn WHERE account_id = ? AND merchant = ? "
                + "AND txn_date = DATE '2026-04-16'", Long.class, card, PHARMACY);
        marks.unmark(april);
        // a row the rule's pass has not reached yet: as after an import whose pass failed
        jdbc.update("UPDATE txn SET tax_deductible = false, tax_type = NULL, tax_source = NULL, tax_rule_id = NULL "
                + "WHERE account_id = ? AND txn_date = DATE '2026-05-10' AND merchant = ?", card, PHARMACY);
        assertThat(marked(card)).isEmpty();

        listener.onReady();

        assertThat(marked(card)).as("the untouched row is marked; the one you unmarked is not")
                .containsExactly("2026-05-10 CVS/PHARMACY MEDICAL RULE");
    }
}
