package com.finalysis.categorize.eval;

import com.finalysis.ai.ActiveProviders;
import com.finalysis.ai.AiPath;
import com.finalysis.ai.AiProviders;
import com.finalysis.ai.TextEmbedder;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.categorize.AiCategorizer;
import com.finalysis.categorize.AiCategorizer.AiRunResult;
import com.finalysis.categorize.eval.Edition2Scoring.Score;
import com.finalysis.categorize.eval.EvalGuards.GitState;
import com.finalysis.chat.eval.ChatEvalTarget;
import com.finalysis.support.SampleEdition2;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * One run of the edition 2 categorization evaluation (docs/plans/phase-10.md §14), from the path's check to the
 * report: what {@link Edition2CategorizationEvalIT} does with a real model and {@code Edition2EvalRunTest} with a fake
 * one, so everything around the model's answers is run before a run is paid for. The caller writes the report.
 */
class Edition2EvalRun {

    /** A run stops asking after this many passes; each takes up to {@code max-items-per-run} merchants. */
    static final int MAX_PASSES = 6;

    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final AiCategorizer categorizer;
    private final AiProviders providers;
    private final ActiveProviders active;
    private final TextEmbedder embedder;
    private final Environment environment;

    Edition2EvalRun(SampleDataImport sample, JdbcTemplate jdbc, AiCategorizer categorizer, AiProviders providers,
                    ActiveProviders active, TextEmbedder embedder, Environment environment) {
        this.sample = sample;
        this.jdbc = jdbc;
        this.categorizer = categorizer;
        this.providers = providers;
        this.active = active;
        this.embedder = embedder;
        this.environment = environment;
    }

    /** Imports the ten years, scores the rules, lets Corgi run until nothing is left or the passes end, scores again. */
    Edition2Report run(ChatEvalTarget target, GitState git, Instant startedAt) throws Exception {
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
        return new Edition2Report(git, startedAt, SampleEdition2.lock(), connected.describe(),
                chatModel, embedder.modelId(), settings, rules, withCorgi, cost, timings, run);

    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
