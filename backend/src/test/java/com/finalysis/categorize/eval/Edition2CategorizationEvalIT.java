package com.finalysis.categorize.eval;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.ActiveProviders;
import com.finalysis.ai.AiPath;
import com.finalysis.ai.AiProviders;
import com.finalysis.ai.TextEmbedder;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.categorize.AiCategorizer;
import com.finalysis.categorize.AiCategorizer.AiRunResult;
import com.finalysis.categorize.eval.Edition2Scoring.Score;
import com.finalysis.categorize.eval.EvalGuards.EvalRefusedException;
import com.finalysis.categorize.eval.EvalGuards.GitState;
import com.finalysis.chat.eval.ChatEvalTarget;
import com.finalysis.support.EvalDatabaseGuard;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.NoCloudAiGuard;
import com.finalysis.support.SampleEdition2;
import com.finalysis.vault.PlainDatabaseConnection;
import com.finalysis.vault.VaultService;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The live categorization evaluation on edition 2 of the sample data (docs/plans/phase-10.md §14): the ten generated
 * years imported through the API, the rules as after any import, then Corgi as the app runs it (its configured
 * threshold for the path, examples on), scored against the generator's answer key by transaction and by merchant.
 * Never part of {@code ./mvnw verify}: it runs only under the {@code ai-eval} profile with {@code -Deval.set=edition2}.
 * <pre>
 * cd backend &amp;&amp; ./mvnw test -Pai-eval -Deval.set=edition2
 * cd backend &amp;&amp; ./mvnw test -Pai-eval -Deval.set=edition2 -Deval.provider=ollama \
 *     -Deval.baseUrl=http://&lt;host&gt;:11434 -Deval.model=&lt;ollama tag&gt;
 * </pre>
 * Only synthetic data is sent, and only what {@code OutboundPayloadGuard} allows; the key's labels never reach the
 * database or a model. Results go to {@code docs/eval/edition2-categorization-*} and the console. Needs
 * {@code python3} for the generator.
 */
@Tag(NoCloudAiGuard.EVAL_TAG)
@EnabledIfSystemProperty(named = NoCloudAiGuard.EVAL_PROPERTY, matches = "true")
@EnabledIfSystemProperty(named = "eval.set", matches = Edition2CategorizationEvalIT.SET)
@IntegrationTest
@AutoConfigureMockMvc
@ActiveProfiles("aws")
@TestPropertySource(properties = "finalysis.ai.categorization.run-after-import=false")
class Edition2CategorizationEvalIT {

    static final String SET = "edition2";
    static final Path RESULTS = CategorizationLiveEvalIT.RESULTS;
    /** A run stops asking after this many passes; each takes up to {@code max-items-per-run} merchants. */
    static final int MAX_PASSES = 6;

    private static ChatEvalTarget target;
    private static String model;
    private static GitState git;
    private static Instant startedAt;

    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final AiCategorizer categorizer;
    private final AiProviders providers;
    private final ActiveProviders active;
    private final TextEmbedder embedder;
    private final Environment environment;
    private final PlainDatabaseConnection plainDatabase;
    private final VaultService vault;
    private final PostgreSQLContainer postgres;

    Edition2CategorizationEvalIT(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper,
            AiCategorizer categorizer, AiProviders providers, ActiveProviders active, TextEmbedder embedder,
            Environment environment, PlainDatabaseConnection plainDatabase, VaultService vault,
            PostgreSQLContainer postgres) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, jsonMapper);
        this.jdbc = jdbc;
        this.categorizer = categorizer;
        this.providers = providers;
        this.active = active;
        this.embedder = embedder;
        this.environment = environment;
        this.plainDatabase = plainDatabase;
        this.vault = vault;
        this.postgres = postgres;
    }

    @BeforeAll
    static void guards() {
        target = ChatEvalTarget.parse(System.getProperty(ChatEvalTarget.PROVIDER_PROPERTY),
                System.getProperty(ChatEvalTarget.BASE_URL_PROPERTY));
        model = target.ollama() ? CategorizationLiveEvalIT.ollamaModel(System.getProperty("eval.model")) : null;
        if (!target.ollama() && System.getProperty("eval.model") != null) {
            throw new EvalRefusedException("-Deval.model chooses an Ollama model; on Cloud the categorization model "
                    + "is the configured one (finalysis.ai.roles.categorization)");
        }
        git = GitState.readOrUnknown(CategorizationLiveEvalIT.REPOSITORY);
        startedAt = Instant.now();
    }

    /** Cloud, or on Ollama a context that starts Off with the model tag, switched to in {@link #evaluate()}. */
    @DynamicPropertySource
    static void path(DynamicPropertyRegistry registry) {
        if (target.ollama()) {
            registry.add("finalysis.ai.ollama.models.chat", () -> model);
            registry.add("finalysis.ai.default-path", () -> "OFF");
        } else {
            registry.add("finalysis.ai.default-path", () -> "CLOUD");
        }
    }

    @AfterEach
    void deleteWhatTheRunLeft() {
        jdbc.update("DELETE FROM merchant_embedding");
        support.deleteCreatedAccounts();
    }

    @Test
    void evaluate() throws Exception {
        ChatEvalTarget connected = target.connect(providers);
        if (active.path() == AiPath.OFF || active.path() != connected.path() || !active.usable()
                || !embedder.enabled()) {
            throw new IllegalStateException("The evaluation needs AI on the " + connected.path()
                    + " path, with a chat and an embedding model");
        }
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class);
        if (existing == null || existing != 0) {
            throw new IllegalStateException("The evaluation needs a database with no txns; found " + existing);
        }
        List<String[]> key = SampleEdition2.answerKey();

        long start = System.nanoTime();
        Map<String, Long> accounts = sample.load();
        long importMillis = millisSince(start);
        Score rules = Edition2Scoring.of(Edition2Rows.read(jdbc, accounts, key));

        start = System.nanoTime();
        int passes = 0;
        int calls = 0;
        int retries = 0;
        int sent = 0;
        int withExamples = 0;
        int lowConfidence = 0;
        int invalid = 0;
        int withheld = 0;
        int blocked = 0;
        int embeddingCalls = 0;
        int embedded = 0;
        long inputTokens = 0;
        long outputTokens = 0;
        long embeddingTokens = 0;
        boolean lowerBound = false;
        AiRunResult result;
        do {
            result = categorizer.run(false);
            passes++;
            calls += result.calls();
            retries += result.retries();
            sent += result.itemsSent();
            withExamples += result.itemsWithExamples();
            lowConfidence += result.itemsLowConfidence();
            invalid += result.itemsInvalid();
            withheld = Math.max(withheld, result.personToPerson());
            blocked = Math.max(blocked, result.redactionBlocked());
            inputTokens += result.inputTokens();
            outputTokens += result.outputTokens();
            embeddingCalls += result.embeddings().calls();
            embedded += result.embeddings().embedded();
            embeddingTokens += result.embeddings().inputTokens();
            lowerBound |= result.callsWithoutUsage() + result.embeddings().callsWithoutUsage() > 0;
        } while (result.status() == AiCategorizer.Status.DONE && result.itemsRemaining() > 0 && passes < MAX_PASSES);
        long aiMillis = millisSince(start);
        Score withCorgi = Edition2Scoring.of(Edition2Rows.read(jdbc, accounts, key));

        String chatModel = active.categorization().modelId();
        BigDecimal cost = connected.ollama() ? null
                : EvalPrices.load().cost(chatModel, inputTokens, outputTokens, embedder.modelId(), embeddingTokens);
        Map<String, Long> timings = new LinkedHashMap<>();
        timings.put("Import of " + SampleEdition2.manifest().size() + " statements (with the rules)", importMillis);
        timings.put("Corgi's run (embeddings and model calls)", aiMillis);
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("Last pass's status", result.status().name());
        run.put("Passes", passes);
        run.put("Merchants sent to the model", sent);
        run.put("of them with examples", withExamples);
        run.put("Answers below the threshold", lowConfidence);
        run.put("Invalid answers", invalid);
        run.put("Payments to a person, never sent", withheld);
        run.put("Held back by redaction", blocked);
        run.put("Merchants still waiting", result.itemsRemaining());
        run.put("Model calls", calls);
        run.put("Retries", retries);
        run.put("Input tokens", inputTokens);
        run.put("Output tokens", outputTokens);
        run.put("Embedding calls", embeddingCalls);
        run.put("Merchants embedded", embedded);
        run.put("Embedding input tokens", embeddingTokens);
        run.put("Cost is a lower bound (a call reported no usage)", lowerBound);
        Map<String, String> settings = new LinkedHashMap<>();
        for (String name : List.of("finalysis.ai.categorization.min-confidence",
                "finalysis.ai.categorization.min-confidence-by-path." + connected.path().name(),
                "finalysis.ai.categorization.batch-size", "finalysis.ai.categorization.max-items-per-run",
                "finalysis.ai.categorization.examples.min-similarity")) {
            String value = environment.getProperty(name);
            if (value != null) {
                settings.put(name, value);
            }
        }
        Edition2Report report = new Edition2Report(git, startedAt, SampleEdition2.lock(), connected.describe(),
                chatModel, embedder.modelId(), settings, rules, withCorgi, cost, timings, run);

        EvalDatabaseGuard.check(plainDatabase, vault.status(), postgres);
        List<Path> files = report.write(RESULTS);
        System.out.println(report.consoleSummary());
        System.out.println("Results: " + files.get(0) + " and " + files.get(1));
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
