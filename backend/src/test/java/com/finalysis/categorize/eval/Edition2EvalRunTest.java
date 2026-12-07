package com.finalysis.categorize.eval;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.ActiveProviders;
import com.finalysis.ai.AiProviders;
import com.finalysis.ai.TextEmbedder;
import com.finalysis.categorize.AiCategorizer;
import com.finalysis.categorize.CategorizationPromptBuilder;
import com.finalysis.categorize.eval.Edition2CategorizationEvalIT.Guarded;
import com.finalysis.categorize.eval.EvalGuards.GitState;
import com.finalysis.support.AiIntegrationTest;
import com.finalysis.support.FakeChatModel;
import com.finalysis.support.FakeEmbeddingModel;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.MavenCommand;
import com.finalysis.support.SampleEdition2;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Run 5 of step 10-8 without a model (docs/plans/phase-10.md §14): the command's own properties through the guards,
 * then the run {@link Edition2CategorizationEvalIT} makes, by the same {@link Edition2EvalRun}, on the Cloud path with
 * a fake model that answers every merchant "Shopping". The ten years are imported, the rules scored, Corgi asked in
 * passes until nothing is left, the result scored against the key and the report written. The answers are wrong on
 * purpose; what is checked is that the run ends and reports.
 */
@AiIntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "finalysis.ai.categorization.run-after-import=false")
@Tag(BuildLevels.SLOW)
class Edition2EvalRunTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ImportTestSupport support;
    private final Edition2EvalRun run;
    private final JdbcTemplate jdbc;
    private final FakeChatModel model;
    private final FakeEmbeddingModel embeddingModel;

    Edition2EvalRunTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper,
                        AiCategorizer categorizer, AiProviders providers, ActiveProviders active,
                        TextEmbedder embedder, Environment environment, FakeChatModel model,
                        FakeEmbeddingModel embeddingModel) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.run = new Edition2EvalRun(SampleEdition2.importer(support, jsonMapper), jdbc, categorizer, providers,
                active, embedder, environment);
        this.jdbc = jdbc;
        this.model = model;
        this.embeddingModel = embeddingModel;
    }

    @AfterEach
    void deleteWhatTheRunLeft() {
        model.reset();
        embeddingModel.reset();
        jdbc.update("DELETE FROM merchant_embedding");
        support.deleteCreatedAccounts();
    }

    /** Every item of the batch answered Shopping at 0.92, by the keys the prompt carries. */
    private static String answer(Prompt prompt) {
        String user = prompt.getInstructions().get(1).getText();
        String open = CategorizationPromptBuilder.OPEN_TAG;
        JsonNode items = JSON.readTree(user.substring(user.indexOf(open) + open.length(),
                user.lastIndexOf(CategorizationPromptBuilder.CLOSE_TAG))).get("items");
        List<Map<String, Object>> answers = new ArrayList<>();
        items.forEach(item -> answers.add(Map.of("key", item.get("key").asString(), "category", "Shopping",
                "confidence", 0.92)));
        return JSON.writeValueAsString(Map.of("answers", answers));
    }

    @Test
    void run5sCommandGoesFromItsGuardsToAWrittenReport(@TempDir Path results) throws Exception {
        Guarded guarded = Edition2CategorizationEvalIT.guards(MavenCommand.parse(MavenCommand.RUN_5)::property);
        model.answering(Edition2EvalRunTest::answer, 300, 40);

        Edition2Report report = run.run(guarded.target(), new GitState("0123456789abcdef", false),
                Instant.parse("2026-12-03T00:00:00Z"));

        assertThat(report.target()).isEqualTo("Path: Cloud (Amazon Bedrock)");
        assertThat(report.model()).isEqualTo(AiIntegrationTest.CATEGORIZATION_MODEL);
        assertThat(report.rules().transactions().byAi()).isZero();
        assertThat(report.run()).containsEntry("Last pass's status", "DONE").containsEntry("Merchants still waiting", 0);
        assertThat((Integer) report.run().get("Merchants sent to the model")).as("what the rules left")
                .isBetween(30, 150);
        assertThat((Integer) report.run().get("Model calls")).isPositive();
        assertThat(report.withCorgi().transactions().byAi()).as("the fake's answers were stored").isGreaterThan(1000);
        assertThat(report.withCorgi().transactions().total()).isEqualTo(SampleEdition2.answerKey().size());

        List<Path> files = report.write(results);
        assertThat(files.get(0).getFileName().toString())
                .isEqualTo("edition2-categorization-0123456789ab-20261203T000000Z.json");
        assertThat(Files.readString(files.get(1))).contains("Path: Cloud (Amazon Bedrock)")
                .contains("## Wrong against the key");
        assertThat(report.consoleSummary()).isNotBlank();
    }

    /** The live run's cost line needs a price for the two models the {@code aws} profile configures. */
    @Test
    void theCloudProfilesCategorizationAndEmbeddingModelsArePriced() throws Exception {
        String aws = Files.readString(Path.of("src/main/resources/application-aws.yml"));
        String roles = aws.substring(aws.indexOf("\n    roles:\n"));
        EvalPrices prices = EvalPrices.load();
        for (String role : List.of("categorization", "embedding")) {
            Matcher configured = Pattern.compile("(?m)^      " + role + ": (\\S+)").matcher(roles);
            assertThat(configured.find()).as("finalysis.ai.roles." + role).isTrue();
            assertThat(prices.models()).as(role).containsKey(configured.group(1));
        }
        assertThat(aws).contains("categorization: us.anthropic.claude-haiku-4-5-20251001-v1:0");
    }
}
