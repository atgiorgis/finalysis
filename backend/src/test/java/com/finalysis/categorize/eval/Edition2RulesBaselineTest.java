package com.finalysis.categorize.eval;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.categorize.eval.Edition2Scoring.Score;
import com.finalysis.categorize.eval.EvalGuards.GitState;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * The part of the edition 2 categorization evaluation that needs no model (docs/plans/phase-10.md §14): the ten years
 * imported, the rules as after any import, and their score against the generator's key by transaction and by
 * merchant, through the same reader, scoring and report as {@link Edition2CategorizationEvalIT}. What the rules leave
 * is what Corgi is asked about in the live run. AI is off here, as in every test.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Tag(BuildLevels.SLOW)
class Edition2RulesBaselineTest {

    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;

    Edition2RulesBaselineTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, jsonMapper);
        this.jdbc = jdbc;
    }

    @AfterEach
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    @Test
    void theRulesAloneAgainstTheGeneratorsKey(@TempDir Path temp) throws Exception {
        List<String[]> key = SampleEdition2.answerKey();
        Map<String, Long> accounts = sample.load();

        Score rules = Edition2Scoring.of(Edition2Rows.read(jdbc, accounts, key));

        assertThat(rules.transactions().total()).isEqualTo(key.size());
        assertThat(rules.transactions().byAi()).as("no model in a test").isZero();
        assertThat(rules.transactions().byRules() + rules.transactions().review()).isEqualTo(key.size());
        assertThat(rules.merchants().total()).isBetween(150, 300);
        // The seed rules know edition 1's merchants and common words; a good part of the invented ones is left.
        assertThat(rules.transactions().percent(rules.transactions().byRules()).doubleValue()).isBetween(55.0, 95.0);
        assertThat(rules.merchants().review()).as("merchants left for Corgi").isBetween(30, 150);
        assertThat(rules.review()).isNotEmpty().allSatisfy(miss -> assertThat(miss.predicted()).isNull());

        Edition2Report report = new Edition2Report(new GitState("0123456789abcdef", false),
                Instant.parse("2026-12-02T12:00:00Z"), SampleEdition2.lock(), "no model (rules only)", "none", "none",
                Map.of(), rules, rules, null, Map.of(), Map.of());
        List<Path> files = report.write(temp);
        assertThat(files.get(0).getFileName().toString())
                .isEqualTo("edition2-categorization-0123456789ab-20261202T120000Z.json");
        String markdown = Files.readString(files.get(1));
        assertThat(markdown).contains("| Categorized by the rules (rule coverage) | " + rules.transactions().byRules())
                .contains("## Wrong against the key").contains("## Left for review")
                .contains("SHA-256 `" + SampleEdition2.lock().get("sha256") + "`");
        assertThat(Files.readString(files.get(0))).contains("\"rulesOnly\"").contains("\"withCorgi\"");
        System.out.println(report.consoleSummary());
        rules.wrong().forEach(miss -> System.out.println("  rules wrong: " + miss));
    }
}
