package com.finalysis.categorize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/categorization/pending} (docs/plans/phase-10.md §16.1): what the Overview's notice counts. A txn
 * waits for the AI only if the next run would send it; what the AI already left for review, what no run sends, and
 * what isn't the AI's to categorize don't. With AI off, as here, the count is the same and nothing is called: the
 * read never starts a run. Synthetic rows only; counts are compared with the ones before, since other tests' rows
 * are none of this test's business.
 */
@IntegrationTest
@AutoConfigureMockMvc
class CategorizationPendingTest {

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbc;
    private final CategorizeRows rows;
    private final CategorizationService categorization;

    CategorizationPendingTest(MockMvc mockMvc, JsonMapper jsonMapper, JdbcTemplate jdbc, MerchantCleaner cleaner,
                              CategorizationService categorization) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.jdbc = jdbc;
        this.rows = new CategorizeRows(jdbc, cleaner);
        this.categorization = categorization;
    }

    @AfterEach
    void cleanUp() {
        rows.deleteAccounts();
    }

    private JsonNode pending() throws Exception {
        return jsonMapper.readTree(mockMvc.perform(get("/api/categorization/pending"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void countsTheTxnsTheNextAiRunWouldSendAndNoOthers() throws Exception {
        JsonNode before = pending();

        rows.account("Pending Checking", "CHECKING", "7201");
        rows.txn("ZZYZX QUILLWORKS 4471", "-12.00", "2019-03-31");
        rows.txn("ZZYZX QUILLWORKS 4471", "-14.00");
        rows.txn("QUORVEX HOLLOW", "3.00");
        long ruled = rows.txn("SQ *BLUE BEAN CAFE 4412", "-6.25");
        long unsure = rows.txn("VELLUM AND WREN 12", "-8.00");
        long person = rows.txn("ZZ PAYMENT TO A PERSON", "-40.00");
        long transfer = rows.txn("ZZ MOVE BETWEEN ACCOUNTS", "-100.00");
        long excluded = rows.txn("ZZ MARKED NOT A TRANSFER", "-70.00");
        long bare = rows.txn("ZZ NO MERCHANT ROW", "-1.00");
        categorization.categorizeAll();
        assertThat(rows.source(ruled)).isEqualTo("RULE");
        jdbc.update("UPDATE txn SET ai_review_reason = 'LOW_CONFIDENCE', ai_review_at = now() WHERE id = ?", unsure);
        jdbc.update("UPDATE txn SET counterparty = 'JANE Q SAMPLE' WHERE id = ?", person);
        jdbc.update("UPDATE txn SET is_transfer = true WHERE id = ?", transfer);
        jdbc.update("UPDATE txn SET transfer_excluded = true WHERE id = ?", excluded);
        jdbc.update("UPDATE txn SET merchant = NULL WHERE id = ?", bare);

        JsonNode after = pending();

        assertThat(after.get("uncategorized").asLong() - before.get("uncategorized").asLong())
                .as("every txn without a category: all but the one a rule categorized").isEqualTo(8);
        assertThat(after.get("waitingForAi").asLong() - before.get("waitingForAi").asLong())
                .as("the three the next run would send: not the one left for review, the person-to-person payment,"
                        + " the transfer, the one marked not a transfer, or the one without a merchant")
                .isEqualTo(3);
    }

    @Test
    void afterTheAiLeftThemForReviewNothingWaits() throws Exception {
        JsonNode before = pending();
        rows.account("Pending Reviewed", "CHECKING", "7202");
        long first = rows.txn("ZZYZX QUILLWORKS 4471", "-12.00");
        long second = rows.txn("QUORVEX HOLLOW", "-5.00");
        assertThat(pending().get("waitingForAi").asLong() - before.get("waitingForAi").asLong()).isEqualTo(2);

        jdbc.update("UPDATE txn SET ai_review_reason = 'LOW_CONFIDENCE', ai_review_at = now() WHERE id IN (?, ?)",
                first, second);

        JsonNode after = pending();
        assertThat(after.get("waitingForAi").asLong()).as("the notice goes away")
                .isEqualTo(before.get("waitingForAi").asLong());
        assertThat(after.get("uncategorized").asLong() - before.get("uncategorized").asLong())
                .as("they still need a category, from the user").isEqualTo(2);
    }
}
