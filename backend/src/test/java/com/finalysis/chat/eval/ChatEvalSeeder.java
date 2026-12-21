package com.finalysis.chat.eval;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.AnalyticsFixture;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.categorize.AiCategorizer;
import com.finalysis.categorize.MerchantEmbeddingStage.EmbeddingRunResult;
import com.finalysis.categorize.MerchantIndexRefresh;
import com.finalysis.chat.ChatInjectionFixture;
import com.finalysis.chat.eval.ChatEvalResults.IndexBuild;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.ReceiptTextFixture;
import com.finalysis.support.SampleEdition2;
import com.finalysis.support.TaxMarkFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * Seeds one dataset of a chat question set (docs/plans/phase-6.md §13.1, step 8) the way the Phase 5 and 6 tests seed
 * it, on the evaluation's own Testcontainers database: imported through the real API, with the key's categories
 * applied, then the search index built by categorization's refresh before any question. One dataset at a time: the
 * previous one is deleted first, and seeding refuses a database that still holds txns.
 * <ul>
 *   <li>{@code SAMPLE}: {@code sample-data/statements/} with {@code answer-key.csv}'s categories, and the accounts
 *       named as a user would name them ({@link #SAMPLE_NAMES}, step 8b), so questions such as "my Summit card" have
 *       an account name to be redacted to its alias, six rows marked tax deductible
 *       ({@link TaxMarkFixture}, step 10-13a), and five receipts with their text ({@link ReceiptTextFixture},
 *       step 10-20; edition 2 gets the same five);</li>
 *   <li>{@code SAMPLE_V2}: edition 2 of the sample data (docs/plans/phase-10.md §14), the ten years
 *       {@code scripts/gen-sample-data.py} generates, with its own answer key's categories and its six accounts named
 *       the same way, and 34 rows marked tax deductible; only an {@code -Deval.edition=2} run asks for it;</li>
 *   <li>{@code FIXTURE}: the analytics fixture ({@code sample-data/analytics/}) with its categories;</li>
 *   <li>{@code INJECTION}: the chat injection fixture ({@code sample-data/chat/injection/}).</li>
 * </ul>
 */
class ChatEvalSeeder {

    /**
     * The sample accounts' names and institutions, by slug: fictional, as in the statements (the descriptions say
     * "APEX VISA AUTOPAY", "SUMMIT CARD ONLINE PMT"). The first dev run seeded "Test 3001" at "Test Bank", so "Summit"
     * and "Apex" in a question named no account and went out as typed (d-l09, d-c06).
     */
    static final Map<String, List<String>> SAMPLE_NAMES = Map.of(
            "northfield-checking", List.of("Northfield Checking", "Northfield Credit Union"),
            "northfield-savings", List.of("Northfield Savings", "Northfield Credit Union"),
            "apex-visa", List.of("Apex Visa", "Apex Bank"),
            "summit-card", List.of("Summit Card", "Summit Financial"),
            "harborline-joint", List.of("Harborline Joint", "Harborline Bank"),
            "crestline-card", List.of("Crestline Card", "Crestline Bank"));

    /** How many times a dataset's index refresh is tried before the run is refused. */
    static final int INDEX_ATTEMPTS = 3;

    private final ImportTestSupport support;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final MerchantIndexRefresh refresh;

    ChatEvalSeeder(MockMvc mvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                   MerchantIndexRefresh refresh) {
        this.support = new ImportTestSupport(mvc, accounts, jdbc);
        this.jdbc = jdbc;
        this.json = json;
        this.refresh = refresh;
    }

    /**
     * @param accounts account ids by the slug the set's citation locators use
     * @param labels   texts the extractor must not read as figures: category names and stored merchants
     */
    record Seeded(Map<String, Long> accounts, List<String> labels, IndexBuild index) {
    }

    /** Deletes whatever an earlier dataset left, then seeds this one and builds its search index. */
    Seeded seed(String dataset) throws Exception {
        clear();
        Integer left = jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class);
        if (left == null || left != 0) {
            throw new IllegalStateException("The evaluation needs a database without txns; found " + left);
        }
        Map<String, Long> accounts = switch (dataset) {
            case "SAMPLE" -> {
                SampleDataImport sample = new SampleDataImport(support, json);
                Map<String, Long> ids = sample.load();
                sample.applyAnswerKey(jdbc, ids);
                ids.forEach((slug, id) -> {
                    List<String> names = SAMPLE_NAMES.get(slug);
                    jdbc.update("UPDATE account SET name = ?, institution = ? WHERE id = ?", names.get(0),
                            names.get(1), id);
                });
                yield ids;
            }
            case ChatEvalEdition.EDITION_2 -> {
                SampleDataImport sample = SampleEdition2.importer(support, json);
                Map<String, Long> ids = sample.load();
                sample.applyAnswerKey(jdbc, ids);
                ids.forEach((slug, id) -> {
                    List<String> names = SAMPLE_NAMES.get(slug);
                    jdbc.update("UPDATE account SET name = ?, institution = ? WHERE id = ?", names.get(0),
                            names.get(1), id);
                });
                yield ids;
            }
            case "FIXTURE" -> new AnalyticsFixture(support, jdbc, json).load().accounts();
            case "INJECTION" -> Map.of("injection-checking", new ChatInjectionFixture(support, jdbc, json).load());
            default -> throw new IllegalArgumentException("Unknown dataset " + dataset);
        };
        markTaxDeductible(dataset);
        attachReceipts(dataset);
        IndexBuild index = buildIndex(dataset);
        List<String> labels = new ArrayList<>(jdbc.queryForList("SELECT name FROM category ORDER BY name",
                String.class));
        labels.addAll(jdbc.queryForList("SELECT DISTINCT merchant FROM txn WHERE merchant IS NOT NULL ORDER BY 1",
                String.class));
        return new Seeded(Map.copyOf(accounts), List.copyOf(labels), index);
    }

    /**
     * The fixed tax-deductible marks of the sample data's two editions (docs/plans/phase-10.md §18.6): the data has
     * none of its own. Refused unless exactly the planned rows were marked, so a changed edition can't shift an
     * expected figure unnoticed.
     */
    private void markTaxDeductible(String dataset) {
        List<TaxMarkFixture.Mark> marks = TaxMarkFixture.marks(dataset);
        if (marks.isEmpty()) {
            return;
        }
        int marked = TaxMarkFixture.apply(jdbc, marks);
        int planned = dataset.equals("SAMPLE") ? TaxMarkFixture.EDITION_1_ROWS : TaxMarkFixture.EDITION_2_ROWS;
        if (marked != planned) {
            throw new IllegalStateException("The tax marks of " + dataset + " are " + planned + " rows; " + marked
                    + " were marked");
        }
    }

    /**
     * The fixed receipts of the sample data's two editions, with their text (docs/plans/phase-10.md §26.4): rows
     * only, no file, nothing read. Refused unless every one found its row, so a changed edition can't shift an
     * expected figure unnoticed.
     */
    private void attachReceipts(String dataset) {
        List<ReceiptTextFixture.Receipt> receipts = ReceiptTextFixture.receipts(dataset);
        int attached = ReceiptTextFixture.apply(jdbc, receipts);
        if (attached != receipts.size()) {
            throw new IllegalStateException("The receipts of " + dataset + " are " + receipts.size() + "; "
                    + attached + " found their row");
        }
    }

    /**
     * The dataset's search index, complete or the run does not go on (docs/plans/phase-10.md §15.2 h). A refresh
     * stops at its first failed embedding call and embeds only what is missing, so it is simply called again, up to
     * {@value #INDEX_ATTEMPTS} times. Run 4 of step 10-8 asked 62 questions on an index one timed-out call had left
     * 16 merchants short: every search then carried a warning the other model's run never saw.
     *
     * @throws ChatEvalGuards.EvalRefusedException the index is still incomplete; none of this dataset's questions
     *                                             was asked
     */
    private IndexBuild buildIndex(String dataset) {
        int embedded = 0;
        int calls = 0;
        Integer cached = null;
        EmbeddingRunResult built = null;
        for (int attempt = 1; attempt <= INDEX_ATTEMPTS; attempt++) {
            built = refresh.refresh();
            embedded += built.embedded();
            calls += built.calls();
            cached = cached == null ? built.cached() : cached;
            if (built.status() == AiCategorizer.Status.DONE) {
                return new IndexBuild(dataset, built.status().name(), built.merchants(), embedded, cached, calls,
                        built.remaining());
            }
            System.err.println("Search index for " + dataset + " not complete after refresh " + attempt + ": "
                    + built.status() + ", " + built.remaining() + " left over");
        }
        throw new ChatEvalGuards.EvalRefusedException("The search index for " + dataset + " is incomplete after "
                + INDEX_ATTEMPTS + " refreshes (" + built.status() + ", " + built.remaining() + " of "
                + built.merchants() + " left over). None of its questions was asked and no report is written: an "
                + "incomplete index is not the model's. Run again.");
    }

    /** Everything a dataset and its conversations leave: conversations, the ledger, the index and the accounts. */
    void clear() {
        jdbc.update("DELETE FROM chat_conversation");
        jdbc.update("DELETE FROM chat_usage");
        jdbc.update("DELETE FROM merchant_embedding");
        jdbc.update("DELETE FROM search_embedding");
        support.deleteCreatedAccounts();
    }
}
