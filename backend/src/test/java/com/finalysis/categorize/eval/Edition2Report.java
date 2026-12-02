package com.finalysis.categorize.eval;

import com.finalysis.categorize.eval.Edition2Scoring.Counts;
import com.finalysis.categorize.eval.Edition2Scoring.Miss;
import com.finalysis.categorize.eval.Edition2Scoring.Score;
import com.finalysis.categorize.eval.EvalGuards.GitState;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The report of one categorization run on edition 2 (docs/plans/phase-10.md §14):
 * {@code docs/eval/edition2-categorization-<commit>-<timestamp>.json} and {@code .md}. Counts by transaction and by
 * merchant, the merchants the key disagrees with or that were left for review, and the times; not every row, since
 * there are about ten thousand.
 *
 * @param lock        the generated data's lock: seed, transactions, statements, sha256
 * @param target      where Corgi ran: the path, and on Ollama the host and version
 * @param rules       the score after the rules alone
 * @param withCorgi   the score after the rules and Corgi
 * @param costUsd     the estimate from the price file; null on Ollama, or when a model has no price
 * @param timings     milliseconds: import, the AI run
 * @param run         the AI run's own counts (items sent, calls, tokens, embeddings)
 */
record Edition2Report(GitState git, Instant startedAt, Map<String, String> lock, String target, String model,
                      String embeddingModel, Map<String, String> settings, Score rules, Score withCorgi,
                      BigDecimal costUsd, Map<String, Long> timings, Map<String, Object> run) {

    static final String PREFIX = "edition2-categorization-";
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    String fileStem() {
        String commit = git.commit().length() > 12 ? git.commit().substring(0, 12) : git.commit();
        return PREFIX + commit + "-" + STAMP.format(startedAt);
    }

    List<Path> write(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path json = dir.resolve(fileStem() + ".json");
        Path markdown = dir.resolve(fileStem() + ".md");
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("commit", git.commit());
        all.put("dirty", git.dirty());
        all.put("startedAt", startedAt.toString());
        all.put("data", lock);
        all.put("target", target);
        all.put("model", model);
        all.put("embeddingModel", embeddingModel);
        all.put("settings", settings);
        all.put("rulesOnly", rules);
        all.put("withCorgi", withCorgi);
        all.put("estimatedCostUsd", costUsd);
        all.put("timingsMillis", timings);
        all.put("run", run);
        Files.writeString(json, JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()
                .writeValueAsString(all) + "\n");
        Files.writeString(markdown, markdown());
        return List.of(json, markdown);
    }

    String markdown() {
        StringBuilder md = new StringBuilder();
        md.append("# Categorization on edition 2 (ten years of synthetic data)\n\n");
        md.append("- Commit: `").append(git.commit()).append(git.dirty() ? "` (working tree dirty)" : "`").append('\n');
        md.append("- Started: ").append(startedAt).append('\n');
        md.append("- Data: edition 2, seed ").append(lock.get("seed")).append(", ").append(lock.get("transactions"))
                .append(" transactions in ").append(lock.get("statements")).append(" statements, SHA-256 `")
                .append(lock.get("sha256")).append("`\n");
        md.append("- Corgi: ").append(target).append(", categorization model `").append(model)
                .append("`, embedding model `").append(embeddingModel).append("`\n");
        settings.forEach((name, value) -> md.append("- `").append(name).append("`: ").append(value).append('\n'));
        md.append("\nScored against the generator's answer key (`answer-key.csv`, the category of every transaction). ")
                .append("The labels are never written to the database. A merchant is a cleaned merchant and a ")
                .append("direction. A single run.\n\n");
        md.append("## Summary\n\n");
        md.append("| | Transactions | Merchants |\n|---|---:|---:|\n");
        line(md, "Total", withCorgi, Counts::total, false);
        line(md, "Categorized by the rules (rule coverage)", withCorgi, Counts::byRules, true);
        line(md, "Categorized by Corgi (AI share)", withCorgi, Counts::byAi, true);
        line(md, "Left for review (review rate)", withCorgi, Counts::review, true);
        line(md, "Wrong against the key", withCorgi, Counts::wrong, true);
        line(md, "Correct against the key", withCorgi, Counts::correct, true);
        md.append("\nRules alone, before Corgi ran: ").append(rules.transactions().byRules()).append(" of ")
                .append(rules.transactions().total()).append(" transactions (")
                .append(rules.transactions().percent(rules.transactions().byRules())).append("%), ")
                .append(rules.merchants().byRules()).append(" of ").append(rules.merchants().total())
                .append(" merchants (").append(rules.merchants().percent(rules.merchants().byRules()))
                .append("%); ").append(rules.transactions().wrong()).append(" transactions wrong.\n");
        misses(md, "Wrong against the key", withCorgi.wrong(), "Predicted", "By");
        misses(md, "Left for review", withCorgi.review(), "Category", "Reason");
        md.append("\n## Times and cost\n\n");
        timings.forEach((name, millis) -> md.append("- ").append(name).append(": ").append(millis).append(" ms\n"));
        run.forEach((name, value) -> md.append("- ").append(name).append(": ").append(value).append('\n'));
        md.append("- Estimated cost: ").append(costUsd == null ? "none (no token price on this path)"
                : "$" + costUsd.toPlainString()).append('\n');
        return md.toString();
    }

    private static void line(StringBuilder md, String name, Score score, java.util.function.ToIntFunction<Counts> of,
                             boolean percent) {
        md.append("| ").append(name).append(" | ").append(cell(score.transactions(), of, percent)).append(" | ")
                .append(cell(score.merchants(), of, percent)).append(" |\n");
    }

    private static String cell(Counts counts, java.util.function.ToIntFunction<Counts> of, boolean percent) {
        int value = of.applyAsInt(counts);
        return percent ? value + " (" + counts.percent(value) + "%)" : String.valueOf(value);
    }

    private static void misses(StringBuilder md, String title, List<Miss> misses, String third, String fourth) {
        md.append("\n## ").append(title).append("\n\n");
        if (misses.isEmpty()) {
            md.append("None.\n");
            return;
        }
        md.append("| Merchant | Direction | Key | ").append(third).append(" | ").append(fourth)
                .append(" | Transactions |\n|---|---|---|---|---|---:|\n");
        for (Miss miss : misses) {
            md.append("| ").append(miss.merchant().replace("|", "/")).append(" | ").append(miss.direction())
                    .append(" | ").append(miss.expected()).append(" | ")
                    .append(miss.predicted() == null ? "—" : miss.predicted()).append(" | ")
                    .append(miss.source() == null ? "—" : miss.source()).append(" | ").append(miss.transactions())
                    .append(" |\n");
        }
    }

    String consoleSummary() {
        Counts t = withCorgi.transactions();
        Counts m = withCorgi.merchants();
        return "Edition 2 categorization: " + t.total() + " transactions, " + m.total() + " merchants; rules "
                + t.percent(t.byRules()) + "% / " + m.percent(m.byRules()) + "%, Corgi " + t.percent(t.byAi()) + "% / "
                + m.percent(m.byAi()) + "%, review " + t.percent(t.review()) + "% / " + m.percent(m.review())
                + "%, wrong " + t.wrong() + " transactions in " + m.wrong() + " merchants";
    }
}
