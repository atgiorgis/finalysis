package com.finalysis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The batch import's two reads (docs/plans/phase-10.md §22): {@code POST /api/imports/check}, which says what an
 * import of a file would do and suggests its account, and {@code GET /api/statements/totals}. Neither writes.
 *
 * <p>A suggestion looks at every account, so each test starts from a database without accounts.
 */
@IntegrationTest
@AutoConfigureMockMvc
class ImportCheckApiTest {

    private static final String CHECKING_APRIL_OFX = "ofx/northfield-checking_2026-04.ofx";
    private static final String CHECKING_MAY_OFX = "ofx/northfield-checking_2026-05.ofx";
    private static final String CHECKING_APRIL_CSV = "statements/northfield-checking_2026-04.csv";
    private static final String SAVINGS_APRIL_CSV = "statements/northfield-savings_2026-04.csv";
    private static final String SAVINGS_MAY_CSV = "statements/northfield-savings_2026-05.csv";
    private static final String PROBLEM = "urn:finalysis:problem:";

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final ImportTestSupport support;

    ImportCheckApiTest(MockMvc mockMvc, JsonMapper jsonMapper, AccountRepository accounts, JdbcTemplate jdbc) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
    }

    @BeforeEach
    void databaseHasNoAccounts() {
        assertThat(support.count("SELECT count(*) FROM account"))
                .as("a suggestion looks at every account, so another test's leftover account would change it")
                .isZero();
    }

    @AfterEach
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    // ------------------------------------------------------------------ the suggestion

    @Test
    void anOfxFileIsSuggestedTheAccountItsNumberEndsIn() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001");
        support.account(AccountType.CHECKING, "4004");
        support.account(AccountType.SAVINGS, "1002");

        check("download.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("ofx"))
                .andExpect(jsonPath("$.accountId").value(checking))
                .andExpect(jsonPath("$.matchedBy").value("CONTENT"))
                .andExpect(jsonPath("$.periodStart").value("2026-04-01"))
                .andExpect(jsonPath("$.periodEnd").value("2026-04-30"))
                .andExpect(jsonPath("$.transactionCount").isNumber())
                .andExpect(jsonPath("$.problem").doesNotExist())
                .andExpect(jsonPath("$.alreadyImported").doesNotExist());
    }

    @Test
    void anOfxFileNoAccountFitsGetsNoSuggestionWhateverItIsNamed() throws Exception {
        support.account(AccountType.CHECKING, "4004", "Northfield Checking", "Northfield");
        support.account(AccountType.SAVINGS, "1001", "Savings", "Northfield");

        check("northfield-checking_2026-04.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("ofx"))
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.matchedBy").doesNotExist())
                .andExpect(jsonPath("$.problem").doesNotExist());
    }

    @Test
    void aChosenAccountTheFileIsNotForIsAProblemNotAnError() throws Exception {
        support.account(AccountType.CHECKING, "1001");
        long savings = support.account(AccountType.SAVINGS, "1002");

        check("download.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX), savings)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(savings))
                .andExpect(jsonPath("$.matchedBy").doesNotExist())
                .andExpect(jsonPath("$.periodStart").doesNotExist())
                .andExpect(jsonPath("$.problem.type").value(PROBLEM + "account-mismatch"))
                .andExpect(jsonPath("$.problem.title").value("Statement is for a different account"));
    }

    @Test
    void aCsvFileGoesToTheOneAccountWhoseMappingReadsIt() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001");
        support.account(AccountType.CREDIT_CARD, "2001");
        saveSuggestedMapping(checking, CHECKING_APRIL_CSV);

        check("export.csv", ImportTestSupport.sample(CHECKING_APRIL_CSV), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("csv"))
                .andExpect(jsonPath("$.accountId").value(checking))
                .andExpect(jsonPath("$.matchedBy").value("CONTENT"))
                .andExpect(jsonPath("$.periodStart").value("2026-04-01"))
                .andExpect(jsonPath("$.transactionCount").value(ImportTestSupport.answerKey(CHECKING_APRIL_CSV).size()));
    }

    @Test
    void twoAccountsWithOneCsvLayoutAreToldApartByTheFileName() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001", "Northfield Checking", "Northfield");
        long savings = support.account(AccountType.SAVINGS, "1002", "Northfield Savings", "Northfield");
        saveSuggestedMapping(checking, CHECKING_APRIL_CSV);
        saveSuggestedMapping(savings, SAVINGS_APRIL_CSV);
        byte[] may = ImportTestSupport.sample(SAVINGS_MAY_CSV);

        check("northfield-savings_2026-05.csv", may, null)
                .andExpect(jsonPath("$.accountId").value(savings))
                .andExpect(jsonPath("$.matchedBy").value("ACCOUNT_NAME"));
        check("activity-1002.csv", may, null)
                .andExpect(jsonPath("$.accountId").value(savings))
                .andExpect(jsonPath("$.matchedBy").value("LAST_FOUR_IN_NAME"));
        // Nothing in the name: no suggestion, but both mappings read one period, so it is known.
        check("export.csv", may, null)
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.periodStart").exists());

        // Once April is in, a file named like it goes to its account.
        support.upload(savings, "stmt (4).csv", ImportTestSupport.sample(SAVINGS_APRIL_CSV))
                .andExpect(status().isCreated());
        check("stmt (5).csv", may, null)
                .andExpect(jsonPath("$.accountId").value(savings))
                .andExpect(jsonPath("$.matchedBy").value("EARLIER_FILE_NAME"));
        // The user's own choice is checked as it is, with no suggestion.
        check("stmt (5).csv", may, checking)
                .andExpect(jsonPath("$.accountId").value(checking))
                .andExpect(jsonPath("$.matchedBy").doesNotExist());
    }

    @Test
    void anAccountWithoutAMappingIsSuggestedWithTheProblemTheImportWouldHave() throws Exception {
        long only = support.account(AccountType.CHECKING, "1001");

        check("export.csv", ImportTestSupport.sample(CHECKING_APRIL_CSV), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(only))
                .andExpect(jsonPath("$.matchedBy").value("ONLY_ACCOUNT"))
                .andExpect(jsonPath("$.periodStart").doesNotExist())
                .andExpect(jsonPath("$.problem.type").value(PROBLEM + "mapping-required"));
    }

    // ------------------------------------------------------------------ already imported, refusals, no writes

    @Test
    void aFileAlreadyImportedIsNamedWithItsStatementUnderAnyName() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001");
        long savings = support.account(AccountType.SAVINGS, "1002");
        byte[] april = ImportTestSupport.sample(CHECKING_APRIL_OFX);
        long statement = json(support.upload(checking, "april.ofx", april).andExpect(status().isCreated()))
                .get("statementId").asLong();

        check("renamed.ofx", april, savings)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyImported.statementId").value(statement))
                .andExpect(jsonPath("$.alreadyImported.accountId").value(checking))
                .andExpect(jsonPath("$.accountId").value(checking))
                .andExpect(jsonPath("$.periodStart").value("2026-04-01"))
                .andExpect(jsonPath("$.problem").doesNotExist());
    }

    @Test
    void aFileNoImportCouldTakeIsRefusedAsTheImportRefusesIt() throws Exception {
        support.account(AccountType.CHECKING, "1001");

        check("statement.xlsx", new byte[] {'P', 'K', 3, 4, 0, 0}, null)
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.type").value(PROBLEM + "unsupported-format"));
        check("statement.ofx", new byte[0], null)
                .andExpect(status().isUnsupportedMediaType());
        check("download.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX), 987_654_321L)
                .andExpect(status().isNotFound());
    }

    @Test
    void aCheckWritesNothing() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001");
        support.account(AccountType.SAVINGS, "1002");
        saveSuggestedMapping(checking, CHECKING_APRIL_CSV);
        String before = rowCounts();

        check("download.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX), null).andExpect(status().isOk());
        check("export.csv", ImportTestSupport.sample(CHECKING_APRIL_CSV), null).andExpect(status().isOk());
        check("export.csv", ImportTestSupport.sample(CHECKING_APRIL_CSV), checking).andExpect(status().isOk());
        check("notes.pdf", "%PDF-1.4 not really".getBytes(StandardCharsets.US_ASCII), null);

        assertThat(rowCounts()).isEqualTo(before);
        // The mapping is still unused: a check is not an import.
        assertThat(support.count("SELECT count(*) FROM csv_mapping WHERE used_at IS NOT NULL")).isZero();
    }

    // ------------------------------------------------------------------ totals

    @Test
    void totalsCountTheStatementsTheirTransactionsAndTheOnesToReview() throws Exception {
        long checking = support.account(AccountType.CHECKING, "1001");
        JsonNode april = json(support.upload(checking, "april.ofx", ImportTestSupport.sample(CHECKING_APRIL_OFX))
                .andExpect(status().isCreated()));
        JsonNode may = json(support.upload(checking, "may.ofx", ImportTestSupport.sample(CHECKING_MAY_OFX))
                .andExpect(status().isCreated()));
        List<JsonNode> summaries = List.of(april, may);
        int inserted = april.get("inserted").asInt() + may.get("inserted").asInt();
        long toReview = summaries.stream().filter(s -> s.get("status").asString().equals("NEEDS_REVIEW")).count();
        String ids = april.get("statementId").asLong() + "," + may.get("statementId").asLong();

        // An id that is no statement (deleted since, say) is in no count.
        mockMvc.perform(get("/api/statements/totals").param("ids", ids + ",987654321"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statements").value(2))
                .andExpect(jsonPath("$.transactions").value(inserted))
                .andExpect(jsonPath("$.needsReview").value((int) toReview));
        mockMvc.perform(get("/api/statements/totals").param("ids", String.valueOf(april.get("statementId").asLong())))
                .andExpect(jsonPath("$.statements").value(1))
                .andExpect(jsonPath("$.transactions").value(april.get("inserted").asInt()));
        assertThat(inserted).isEqualTo(support.count("SELECT count(*) FROM txn WHERE account_id = ?", checking));
    }

    @Test
    void totalsTakeOneToTwentyIds() throws Exception {
        mockMvc.perform(get("/api/statements/totals").param("ids", ""))
                .andExpect(status().isBadRequest());
        String tooMany = LongStream.rangeClosed(1, StatementImportService.MAX_BATCH + 1L).mapToObj(String::valueOf)
                .collect(Collectors.joining(","));
        mockMvc.perform(get("/api/statements/totals").param("ids", tooMany))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("ids"));
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions check(String fileName, byte[] bytes, Long accountId) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/imports/check")
                .file(new MockMultipartFile("file", fileName, "application/octet-stream", bytes));
        if (accountId != null) {
            request.param("accountId", String.valueOf(accountId));
        }
        return mockMvc.perform(request);
    }

    /** Saves the mapping the preview suggests for a sample file, as the Import page's "Use this mapping" does. */
    private void saveSuggestedMapping(long accountId, String sample) throws Exception {
        JsonNode preview = json(support.preview(accountId, "sample.csv", ImportTestSupport.sample(sample))
                .andExpect(status().isOk()));
        support.putMapping(accountId, preview.get("suggestedMapping").get("mapping").toString())
                .andExpect(status().isCreated());
    }

    private JsonNode json(ResultActions result) throws Exception {
        return jsonMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String rowCounts() {
        List<String> counts = new ArrayList<>();
        for (String table : List.of("account", "statement", "txn", "unparsed_upload", "csv_mapping", "transfer_link")) {
            counts.add(table + "=" + support.count("SELECT count(*) FROM " + table));
        }
        return String.join(",", counts);
    }
}
