package com.finalysis.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.categorize.CategorizeRows;
import com.finalysis.categorize.MerchantCleaner;
import com.finalysis.support.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tax-deductible mark over the transaction API (ACC-02, docs/plans/phase-10.md §18.1 to §18.3): a txn is unmarked
 * until the user marks it; the mark has a type and an optional note; "mark all from this merchant" marks the
 * merchant's txns in both directions and keeps what the user set one by one; its undo removes the rule and its marks;
 * the list filters by mark and type. Synthetic rows only.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Transactional // each test's accounts, txns and rules roll back
class TaxMarkApiTest {

    private static final String TRANSACTIONS = "/api/transactions";

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbc;
    private final CategorizeRows rows;

    TaxMarkApiTest(MockMvc mockMvc, JsonMapper jsonMapper, JdbcTemplate jdbc, MerchantCleaner cleaner) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.jdbc = jdbc;
        this.rows = new CategorizeRows(jdbc, cleaner);
    }

    private JsonNode json(ResultActions result) throws Exception {
        return jsonMapper.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private ResultActions mark(long id, String body) throws Exception {
        return mockMvc.perform(put(TRANSACTIONS + "/{id}/tax-mark", id).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions markMerchant(String merchant, String type, String note) throws Exception {
        Map<String, String> body = new java.util.HashMap<>(Map.of("merchant", merchant, "taxType", type));
        if (note != null) {
            body.put("note", note);
        }
        return mockMvc.perform(put(TRANSACTIONS + "/merchant-tax-mark").contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(body)));
    }

    /** A txn's mark as stored: "type|note|source", or "unmarked|source". */
    private String stored(long id) {
        return jdbc.queryForObject("""
                SELECT CASE WHEN tax_deductible THEN tax_type || '|' || coalesce(tax_note, '') ELSE 'unmarked' END
                       || '|' || coalesce(tax_source, '')
                FROM txn WHERE id = ?""", String.class, id);
    }

    private List<Long> ids(String... params) throws Exception {
        var request = get(TRANSACTIONS).param("accountId", String.valueOf(account));
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : json(mockMvc.perform(request)).get("items")) {
            ids.add(item.get("id").asLong());
        }
        return ids;
    }

    private long account;

    private void account() {
        account = rows.account("Tax Mark Checking", "CHECKING", "7301");
    }

    // ------------------------------------------------------------------ one transaction

    @Test
    void aTxnIsUnmarkedUntilTheUserMarksItWithATypeAndANote() throws Exception {
        account();
        long clinic = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2026-03-02");

        mockMvc.perform(get(TRANSACTIONS + "/{id}", clinic)).andExpect(status().isOk())
                .andExpect(jsonPath("$.taxDeductible").value(false))
                .andExpect(jsonPath("$.taxType").isEmpty())
                .andExpect(jsonPath("$.taxNote").isEmpty())
                .andExpect(jsonPath("$.taxSource").isEmpty());

        mark(clinic, "{\"taxType\": \"MEDICAL\", \"note\": \"  annual checkup  \"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(clinic))
                .andExpect(jsonPath("$.taxDeductible").value(true))
                .andExpect(jsonPath("$.taxType").value("MEDICAL"))
                .andExpect(jsonPath("$.taxNote").value("annual checkup"))
                .andExpect(jsonPath("$.taxSource").value("USER"));
        assertThat(stored(clinic)).isEqualTo("MEDICAL|annual checkup|USER");

        mark(clinic, "{\"taxType\": \"OTHER\", \"note\": \" \"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.taxType").value("OTHER"))
                .andExpect(jsonPath("$.taxNote").isEmpty());

        mockMvc.perform(delete(TRANSACTIONS + "/{id}/tax-mark", clinic)).andExpect(status().isOk())
                .andExpect(jsonPath("$.taxDeductible").value(false))
                .andExpect(jsonPath("$.taxType").isEmpty())
                .andExpect(jsonPath("$.taxSource").isEmpty());
        assertThat(stored(clinic)).as("without a rule, as if never touched").isEqualTo("unmarked|");
    }

    @Test
    void aMarkNeedsAKnownTypeAShortNoteAndAnExistingTxn() throws Exception {
        account();
        long clinic = rows.txn("QUORVEX CLINIC 4471", "-80.00");

        mark(clinic, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("taxType"));
        mark(clinic, "{\"taxType\": \"IRS_APPROVED\"}").andExpect(status().isBadRequest());
        mark(clinic, "{\"taxType\": \"MEDICAL\", \"note\": \"" + "n".repeat(201) + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("note"));
        mark(clinic, "{\"taxType\": \"MEDICAL\", \"note\": \"" + "n".repeat(200) + "\"}").andExpect(status().isOk());
        mark(999_999_999L, "{\"taxType\": \"MEDICAL\"}").andExpect(status().isNotFound());
        mockMvc.perform(delete(TRANSACTIONS + "/{id}/tax-mark", 999_999_999L)).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ all from a merchant

    @Test
    void markAllFromAMerchantMarksBothDirectionsMakesTheRuleAndKeepsWhatTheUserSet() throws Exception {
        account();
        long old = rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2019-03-31");
        long newest = rows.txn("ZZYZX QUILLWORKS 4471", "-14.00", "2026-05-02");
        long refund = rows.txn("ZZYZX QUILLWORKS 4471", "3.00", "2021-07-09");
        long mine = rows.txn("ZZYZX QUILLWORKS 4471", "-9.00", "2020-01-01");
        long other = rows.txn("QUORVEX HOLLOW", "-5.00");
        mark(mine, "{\"taxType\": \"EDUCATION\", \"note\": \"course books\"}").andExpect(status().isOk());

        JsonNode body = json(markMerchant("  zzyzx  quillworks ", "BUSINESS_EXPENSE", "office supplies"));

        assertThat(body.get("merchant").asString()).as("normalized as merchants are").isEqualTo("ZZYZX QUILLWORKS");
        assertThat(body.get("taxType").asString()).isEqualTo("BUSINESS_EXPENSE");
        assertThat(body.get("ruleAction").asString()).isEqualTo("CREATED");
        assertThat(body.get("marked").asInt()).isEqualTo(3);
        assertThat(body.get("keptYours").asInt()).isEqualTo(1);
        assertThat(stored(old)).isEqualTo("BUSINESS_EXPENSE|office supplies|RULE");
        assertThat(stored(newest)).isEqualTo("BUSINESS_EXPENSE|office supplies|RULE");
        assertThat(stored(refund)).as("a refund from the merchant is marked like its purchases")
                .isEqualTo("BUSINESS_EXPENSE|office supplies|RULE");
        assertThat(stored(mine)).as("a mark you set is kept").isEqualTo("EDUCATION|course books|USER");
        assertThat(stored(other)).as("another merchant is untouched").isEqualTo("unmarked|");
        assertThat(jdbc.queryForList("SELECT merchant || ' ' || tax_type FROM tax_mark_rule", String.class))
                .containsExactly("ZZYZX QUILLWORKS BUSINESS_EXPENSE");

        JsonNode again = json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", "office supplies"));
        assertThat(again.get("ruleAction").asString()).isEqualTo("UNCHANGED");
        JsonNode retyped = json(markMerchant("ZZYZX QUILLWORKS", "OTHER", null));
        assertThat(retyped.get("ruleAction").asString()).as("one rule per merchant, changed in place")
                .isEqualTo("UPDATED");
        assertThat(retyped.get("marked").asInt()).isEqualTo(3);
        assertThat(stored(old)).isEqualTo("OTHER||RULE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_mark_rule", Integer.class)).isEqualTo(1);
    }

    @Test
    void undoRemovesTheRuleAndItsMarksAndKeepsTheUsersOwn() throws Exception {
        account();
        long first = rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2025-03-31");
        long second = rows.txn("ZZYZX QUILLWORKS 4471", "-14.00", "2026-05-02");
        long mine = rows.txn("ZZYZX QUILLWORKS 4471", "-9.00", "2026-01-01");
        long excepted = rows.txn("ZZYZX QUILLWORKS 4471", "-7.00", "2026-02-01");
        mark(mine, "{\"taxType\": \"EDUCATION\"}").andExpect(status().isOk());
        json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", null));

        mockMvc.perform(delete(TRANSACTIONS + "/{id}/tax-mark", excepted)).andExpect(status().isOk())
                .andExpect(jsonPath("$.taxSource").value("USER"));
        assertThat(stored(excepted)).as("your exception to the rule").isEqualTo("unmarked|USER");
        assertThat(json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", null)).get("marked").asInt())
                .as("marking the merchant again leaves your exception unmarked").isEqualTo(2);
        assertThat(stored(excepted)).isEqualTo("unmarked|USER");

        JsonNode undone = json(mockMvc.perform(delete(TRANSACTIONS + "/merchant-tax-mark")
                .param("merchant", "zzyzx quillworks")));

        assertThat(undone.get("merchant").asString()).isEqualTo("ZZYZX QUILLWORKS");
        assertThat(undone.get("ruleRemoved").asBoolean()).isTrue();
        assertThat(undone.get("unmarked").asInt()).isEqualTo(2);
        assertThat(undone.get("keptYours").asInt()).isEqualTo(1);
        assertThat(stored(first)).isEqualTo("unmarked|");
        assertThat(stored(second)).isEqualTo("unmarked|");
        assertThat(stored(mine)).as("a mark you set one by one stays").isEqualTo("EDUCATION||USER");
        assertThat(stored(excepted)).as("with no rule left, no longer an exception to anything")
                .isEqualTo("unmarked|");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_mark_rule", Integer.class)).isZero();

        JsonNode nothing = json(mockMvc.perform(delete(TRANSACTIONS + "/merchant-tax-mark")
                .param("merchant", "ZZYZX QUILLWORKS")));
        assertThat(nothing.get("ruleRemoved").asBoolean()).as("no rule: nothing changes").isFalse();
        assertThat(nothing.get("unmarked").asInt()).isZero();
        assertThat(stored(mine)).isEqualTo("EDUCATION||USER");
    }

    @Test
    void aMerchantMarkNeedsAMerchantWithTxnsAndAKnownType() throws Exception {
        account();
        rows.txn("ZZYZX QUILLWORKS 4471", "-12.00");

        markMerchant("NO SUCH PLACE", "MEDICAL", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("merchant"));
        markMerchant("  ", "MEDICAL", null).andExpect(status().isBadRequest());
        markMerchant("ZZYZX QUILLWORKS", "DEDUCTIBLE", null).andExpect(status().isBadRequest());
        markMerchant("ZZYZX QUILLWORKS", "MEDICAL", "n".repeat(201)).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_mark_rule", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------ the list's filter

    @Test
    void theListFiltersByTheMarkAndItsTypeTogetherWithTheDates() throws Exception {
        account();
        long medical = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2025-03-02");
        long donation = rows.txn("ZZYZX QUILLWORKS 4471", "-25.00", "2025-11-20");
        long lastYear = rows.txn("QUORVEX CLINIC 4471", "-60.00", "2024-06-01");
        long unmarked = rows.txn("QUORVEX HOLLOW", "-5.00", "2025-07-07");
        mark(medical, "{\"taxType\": \"MEDICAL\"}").andExpect(status().isOk());
        mark(donation, "{\"taxType\": \"CHARITABLE_DONATION\"}").andExpect(status().isOk());
        mark(lastYear, "{\"taxType\": \"MEDICAL\"}").andExpect(status().isOk());

        assertThat(ids()).hasSize(4);
        assertThat(ids("taxDeductible", "true")).containsExactly(donation, medical, lastYear);
        assertThat(ids("taxDeductible", "false")).containsExactly(unmarked);
        assertThat(ids("taxType", "MEDICAL")).containsExactly(medical, lastYear);
        assertThat(ids("taxDeductible", "true", "taxType", "CHARITABLE_DONATION")).containsExactly(donation);
        assertThat(ids("taxDeductible", "true", "from", "2025-01-01", "to", "2025-12-31"))
                .as("a whole year").containsExactly(donation, medical);
        assertThat(ids("taxType", "EDUCATION")).isEmpty();

        mockMvc.perform(get(TRANSACTIONS).param("taxDeductible", "false").param("taxType", "MEDICAL"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("taxType"));
        mockMvc.perform(get(TRANSACTIONS).param("taxType", "DEDUCTIBLE")).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ transfers (phase-10 §20.6)

    @Test
    void aTransferBetweenYourOwnAccountsCannotBeMarkedUntilItIsMarkedNotATransfer() throws Exception {
        account();
        long transfer = rows.txn("ZZYZX QUILLWORKS 4471", "-500.00", "2026-03-02");
        long purchase = rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2026-03-05");
        rows.categorize(transfer, "Transfer", "RULE");

        mark(transfer, "{\"taxType\": \"OTHER\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:finalysis:problem:transfer-not-deductible"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("not a transfer")));
        assertThat(stored(transfer)).isEqualTo("unmarked|");

        JsonNode merchant = json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", null));
        assertThat(merchant.get("marked").asInt()).as("the purchase").isEqualTo(1);
        assertThat(merchant.get("transfersSkipped").asInt()).isEqualTo(1);
        assertThat(merchant.get("keptYours").asInt()).isZero();
        assertThat(stored(purchase)).isEqualTo("BUSINESS_EXPENSE||RULE");
        assertThat(stored(transfer)).as("the rule never marks a transfer").isEqualTo("unmarked|");

        jdbc.update("UPDATE txn SET transfer_excluded = true WHERE id = ?", transfer); // "not a transfer"
        mark(transfer, "{\"taxType\": \"OTHER\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.taxDeductible").value(true));
    }

    // ------------------------------------------------------------------ deleting a statement (phase-10 §20.6)

    @Test
    void deletingAStatementAsksFirstWhenMarksSetOneByOneWouldBeLostAndNotForARulesMarks() throws Exception {
        account();
        rows.txn("QUORVEX CLINIC 4471", "-80.00", "2026-03-02");
        rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2026-03-05");
        long statement = rows.statementId();
        json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", null));

        // only a rule's marks: they come back with a new import, so nothing is asked
        mockMvc.perform(delete("/api/statements/{id}", statement).param("confirmLoss", "false"))
                .andExpect(status().isOk());
    }

    @Test
    void deletingAStatementWithYourOwnMarksIsRefusedWithTheirCountUntilConfirmed() throws Exception {
        account();
        long mine = rows.txn("QUORVEX CLINIC 4471", "-80.00", "2026-03-02");
        long alsoMine = rows.txn("QUORVEX CLINIC 4471", "-20.00", "2026-03-09");
        rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2026-03-05");
        long statement = rows.statementId();
        mark(mine, "{\"taxType\": \"MEDICAL\"}").andExpect(status().isOk());
        mark(alsoMine, "{\"taxType\": \"MEDICAL\"}").andExpect(status().isOk());
        json(markMerchant("ZZYZX QUILLWORKS", "BUSINESS_EXPENSE", null));

        mockMvc.perform(delete("/api/statements/{id}", statement)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:finalysis:problem:confirmation-required"))
                .andExpect(jsonPath("$.taxMarksSetByYou").value(2))
                .andExpect(jsonPath("$.receipts").value(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn WHERE statement_id = ?", Integer.class, statement))
                .as("nothing was deleted").isEqualTo(3);

        mockMvc.perform(delete("/api/statements/{id}", statement).param("confirmLoss", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.transactionsDeleted").value(3));
    }

    // ------------------------------------------------------------------ receipts need the vault (phase-10 §20.1)

    @Test
    void withTheVaultOffAReceiptIsRefusedAndNothingIsWrittenAnywhere() throws Exception {
        account();
        long txn = rows.txn("QUORVEX CLINIC 4471", "-80.00");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/transactions/{id}/receipts", txn)
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "r.png", "image/png",
                                com.finalysis.support.ReceiptFiles.plainPng())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:finalysis:problem:no-vault"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt", Integer.class)).isZero();
        mockMvc.perform(get("/api/transactions/{id}/receipts", txn)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get(TRANSACTIONS + "/{id}", txn)).andExpect(jsonPath("$.receiptCount").value(0));
        mockMvc.perform(get("/api/receipts/storage")).andExpect(status().isOk())
                .andExpect(jsonPath("$.vault").value(false)).andExpect(jsonPath("$.freeBytes").isEmpty())
                .andExpect(jsonPath("$.receiptCount").value(0));
    }
}
