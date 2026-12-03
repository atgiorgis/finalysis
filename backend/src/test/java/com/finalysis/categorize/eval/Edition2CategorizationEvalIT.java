package com.finalysis.categorize.eval;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.ActiveProviders;
import com.finalysis.ai.AiProviders;
import com.finalysis.ai.TextEmbedder;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.categorize.AiCategorizer;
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
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.UnaryOperator;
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

    /** @param model on Ollama the model tag; null on Cloud, where the configured categorization model runs */
    record Guarded(ChatEvalTarget target, String model) {
    }

    @BeforeAll
    static void guards() {
        Guarded guarded = guards(System::getProperty);
        target = guarded.target();
        model = guarded.model();
        git = GitState.readOrUnknown(CategorizationLiveEvalIT.REPOSITORY);
        startedAt = Instant.now();
    }

    /**
     * The guards as a function of the properties ({@code Edition2EvalCommandTest} walks the commands through it).
     * {@code -Deval.model} is given only when it has a value: the pom declares {@code eval.model} empty and surefire
     * hands that to every test JVM, so "set" alone says nothing about the command. Reading the empty default as a
     * choice refused the Cloud run of step 10-8 (docs/plans/phase-10.md §14), which names no model.
     *
     * @throws EvalRefusedException naming what the command must say; nothing was touched
     */
    static Guarded guards(UnaryOperator<String> property) {
        ChatEvalTarget target = ChatEvalTarget.parse(property.apply(ChatEvalTarget.PROVIDER_PROPERTY),
                property.apply(ChatEvalTarget.BASE_URL_PROPERTY));
        String named = property.apply("eval.model");
        if (target.ollama()) {
            return new Guarded(target, CategorizationLiveEvalIT.ollamaModel(named));
        }
        if (named != null && !named.isBlank()) {
            throw new EvalRefusedException("-Deval.model chooses an Ollama model; on Cloud the categorization model "
                    + "is the configured one (finalysis.ai.roles.categorization)");
        }
        return new Guarded(target, null);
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
        Edition2Report report = new Edition2EvalRun(sample, jdbc, categorizer, providers, active, embedder, environment)
                .run(target, git, startedAt);

        EvalDatabaseGuard.check(plainDatabase, vault.status(), postgres);
        List<Path> files = report.write(RESULTS);
        System.out.println(report.consoleSummary());
        System.out.println("Results: " + files.get(0) + " and " + files.get(1));
    }
}
