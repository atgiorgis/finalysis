package com.finalysis.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Why a batch import runs transfer detection after each file, as a single import does, and not once after the last
 * (docs/plans/phase-10.md §22.3). A batch is the single import called once per file, in account and period order,
 * so with detection per file it is the one-by-one import by construction. Detection once at the end would be a
 * different program, and these tests compare the two on the same files in the same order:
 * <ul>
 *   <li>on the sample data, which has no two candidates for one side, they give the same links and flags;</li>
 *   <li>with a rival deposit they do not: file by file the first pair links and the rival waits beside it; at the
 *       end nothing links. A different {@code is_transfer} is a different spending total, so detection stays per
 *       file.</li>
 * </ul>
 *
 * <p>Detection covers every account, so each test starts from a database without txns.
 */
@IntegrationTest
@AutoConfigureMockMvc
class BatchTransferDetectionTest {

    /** The sample accounts in the order the batch would take them (the account list's). */
    private static final List<String> SLUGS =
            List.of("northfield-checking", "northfield-savings", "apex-visa", "summit-card");
    private static final String HEADER = "Date,Description,Debit,Credit,Balance\n";
    private static final Map<String, String> MAY = Map.of("periodStart", "2026-05-01", "periodEnd", "2026-05-31");

    enum Detection {
        AFTER_EACH_FILE, ONCE_AFTER_THE_LAST
    }

    /** One file of a batch: where it goes and what a user would send with it. */
    record BatchFile(long accountId, String name, byte[] bytes, Map<String, String> params) {
    }

    /** What a run left: every row with its flag, every link by its two rows, and what waits for the user. */
    record Outcome(List<String> rows, List<String> links, int groupsForReview) {
    }

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbc;
    private final ImportTestSupport support;
    /** Account id → a label that is the same in both runs. */
    private final Map<Long, String> labels = new LinkedHashMap<>();

    /** The real detector, except while a test holds it back to detect once at the end. */
    @MockitoSpyBean
    private TransferDetector detector;

    BatchTransferDetectionTest(MockMvc mockMvc, JsonMapper jsonMapper, AccountRepository accounts,
                               JdbcTemplate jdbc) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.jdbc = jdbc;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
    }

    @BeforeEach
    void databaseHasNoTxns() {
        assertThat(support.count("SELECT count(*) FROM txn"))
                .as("detection covers every account, so another test's leftover rows would change its result")
                .isZero();
    }

    @AfterEach
    void cleanUp() {
        reset(detector);
        support.deleteCreatedAccounts();
        labels.clear();
    }

    @Test
    void onTheSampleDataDetectionAfterEachFileAndOnceAtTheEndGiveTheSameLinks() throws Exception {
        Outcome perFile = run(Detection.AFTER_EACH_FILE, this::sampleBatch);
        cleanUp();
        Outcome atTheEnd = run(Detection.ONCE_AFTER_THE_LAST, this::sampleBatch);

        assertThat(perFile.links()).hasSize(18);
        assertThat(atTheEnd.links()).containsExactlyElementsOf(perFile.links());
        assertThat(atTheEnd.rows()).containsExactlyElementsOf(perFile.rows());
        assertThat(atTheEnd.groupsForReview()).isEqualTo(perFile.groupsForReview()).isZero();
    }

    @Test
    void withARivalDepositTheyDiffer() throws Exception {
        Outcome perFile = run(Detection.AFTER_EACH_FILE, this::rivalBatch);
        cleanUp();
        Outcome atTheEnd = run(Detection.ONCE_AFTER_THE_LAST, this::rivalBatch);

        // File by file: savings A's deposit arrives while it is the withdrawal's only match, and links.
        assertThat(perFile.links()).containsExactly("checking|2026-05-04|-300.00 -> savings-a|2026-05-04|300.00");
        assertThat(perFile.rows()).containsExactly(
                "checking|2026-05-04|-300.00|true",
                "savings-a|2026-05-04|300.00|true",
                "savings-b|2026-05-05|300.00|false");
        // Once at the end: the withdrawal has two possible deposits in two accounts, so nothing is linked.
        assertThat(atTheEnd.links()).isEmpty();
        assertThat(atTheEnd.rows()).allSatisfy(row -> assertThat(row).endsWith("|false"));
        assertThat(atTheEnd.groupsForReview()).isEqualTo(1);
        assertThat(perFile.groupsForReview()).isZero();
    }

    // ------------------------------------------------------------------ the two batches

    private interface Batch {
        List<BatchFile> files() throws Exception;
    }

    /** Every sample statement, ordered as the batch orders files: by account, then by period, oldest first. */
    private List<BatchFile> sampleBatch() throws Exception {
        Map<String, Long> accounts = new LinkedHashMap<>();
        for (String slug : SLUGS) {
            AccountType type = slug.equals("northfield-checking") ? AccountType.CHECKING
                    : slug.equals("northfield-savings") ? AccountType.SAVINGS : AccountType.CREDIT_CARD;
            long id = account(slug, type, String.valueOf(1001 + SLUGS.indexOf(slug)));
            saveSuggestedMapping(id, ImportTestSupport.sample("statements/" + slug + "_2026-04.csv"));
            accounts.put(slug, id);
        }
        return Files.readAllLines(ImportTestSupport.SAMPLE_DATA.resolve("statements-manifest.csv")).stream().skip(1)
                .map(line -> line.split(",", -1))
                .filter(c -> c[0].startsWith("statements/"))
                .sorted(Comparator.<String[], Integer>comparing(c -> SLUGS.indexOf(c[1])).thenComparing(c -> c[2]))
                .map(c -> {
                    Map<String, String> params = new LinkedHashMap<>(Map.of("periodStart", c[2], "periodEnd", c[3]));
                    if (!c[1].startsWith("northfield")) { // the cards print no balances
                        params.putAll(Map.of("openingBalance", c[4], "closingBalance", c[5]));
                    }
                    return new BatchFile(accounts.get(c[1]), Path.of(c[0]).getFileName().toString(),
                            ImportTestSupport.sample(c[0]), params);
                })
                .toList();
    }

    /** One withdrawal, its deposit in savings A, and an equal deposit in savings B a day later. */
    private List<BatchFile> rivalBatch() throws Exception {
        byte[] checking = csv("05/04/2026,TRANSFER OUT,300.00,,700.00");
        byte[] savingsA = csv("05/04/2026,TRANSFER IN,,300.00,1300.00");
        byte[] savingsB = csv("05/05/2026,DEPOSIT,,300.00,2300.00");
        long checkingId = account("checking", AccountType.CHECKING, "1001");
        long savingsAId = account("savings-a", AccountType.SAVINGS, "1002");
        long savingsBId = account("savings-b", AccountType.SAVINGS, "1003");
        saveSuggestedMapping(checkingId, checking);
        saveSuggestedMapping(savingsAId, savingsA);
        saveSuggestedMapping(savingsBId, savingsB);
        return List.of(new BatchFile(checkingId, "checking_2026-05.csv", checking, MAY),
                new BatchFile(savingsAId, "savings-a_2026-05.csv", savingsA, MAY),
                new BatchFile(savingsBId, "savings-b_2026-05.csv", savingsB, MAY));
    }

    // ------------------------------------------------------------------ helpers

    private Outcome run(Detection detection, Batch batch) throws Exception {
        List<BatchFile> files = batch.files();
        if (detection == Detection.ONCE_AFTER_THE_LAST) {
            doReturn(new DetectionResult(0, 0, 0)).when(detector).detect();
        }
        for (BatchFile file : files) {
            support.upload(file.accountId(), file.name(), file.bytes(), file.params())
                    .andExpect(status().isCreated());
        }
        if (detection == Detection.ONCE_AFTER_THE_LAST) {
            assertThat(support.count("SELECT count(*) FROM transfer_link")).as("held back until now").isZero();
            reset(detector);
            detectNow();
        }
        // A further run changes nothing either way, and says how many groups wait for the user.
        DetectionResult settled = detectNow();
        assertThat(settled.linksCreated()).isZero();
        return new Outcome(rows(), links(), settled.groupsForReview());
    }

    private DetectionResult detectNow() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/transfers/detect")).andExpect(status().isOk()).andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsString(), DetectionResult.class);
    }

    private long account(String label, AccountType type, String lastFour) {
        long id = support.account(type, lastFour);
        labels.put(id, label);
        return id;
    }

    private void saveSuggestedMapping(long accountId, byte[] csv) throws Exception {
        JsonNode preview = jsonMapper.readTree(support.preview(accountId, "sample.csv", csv)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        support.putMapping(accountId, preview.get("suggestedMapping").get("mapping").toString())
                .andExpect(status().isCreated());
    }

    private static byte[] csv(String row) {
        return (HEADER + row + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** "account|date|amount|is_transfer" of every row, in a fixed order; with the description on the sample data. */
    private List<String> rows() {
        return jdbc.query("""
                        SELECT account_id, txn_date, amount, is_transfer, source_line_number, statement_id FROM txn
                        ORDER BY account_id, txn_date, statement_id, source_line_number""",
                (rs, row) -> String.join("|", labels.get(rs.getLong(1)), rs.getObject(2, LocalDate.class).toString(),
                        rs.getBigDecimal(3).toPlainString(), String.valueOf(rs.getBoolean(4))));
    }

    /** "account|date|amount -> account|date|amount" of every link, in a fixed order. */
    private List<String> links() {
        return jdbc.query("""
                        SELECT o.account_id, o.txn_date, o.amount, i.account_id, i.txn_date, i.amount
                        FROM transfer_link l
                        JOIN txn o ON o.id = l.out_txn_id
                        JOIN txn i ON i.id = l.in_txn_id
                        ORDER BY o.account_id, o.txn_date, o.id""",
                (rs, row) -> labels.get(rs.getLong(1)) + "|" + rs.getObject(2, LocalDate.class) + "|"
                        + rs.getBigDecimal(3).toPlainString() + " -> " + labels.get(rs.getLong(4)) + "|"
                        + rs.getObject(5, LocalDate.class) + "|" + rs.getBigDecimal(6).toPlainString());
    }
}
