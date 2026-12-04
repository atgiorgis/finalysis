package com.finalysis.chat.eval;

import com.finalysis.chat.AnswerSource;
import com.finalysis.chat.LimitHit;
import com.finalysis.chat.eval.ChatEvalScoring.Shown;
import com.finalysis.chat.eval.ChatEvalScoring.TurnScore;
import com.finalysis.chat.eval.ChatEvalSet.Expect;
import com.finalysis.chat.eval.ChatEvalSet.Question;
import com.finalysis.chat.eval.ChatEvalSet.Turn;
import com.finalysis.chat.grounding.Figure;
import com.finalysis.chat.grounding.FigureExtractor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scores a committed chat report again with today's scorer (docs/plans/phase-10.md §15.4), without a model: a
 * report's JSON holds every shown answer, and scoring is deterministic. It exists so a scorer change applies to the
 * runs before it as to the runs after it. The reports themselves are never edited: old and new are shown side by
 * side.
 *
 * <p>What is scored again is exactly what the scorer change of step 10-10 can move: a refusal turn whose answer had
 * figures. Every other turn keeps its stored score, since its rule did not change. A turn is left alone, and listed,
 * when the figures read from its answer now differ from the stored ones: the run masked labels (merchant and category
 * names holding digits) that a report doesn't keep.
 */
final class ChatEvalRescore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ChatEvalRescore() {
    }

    /** One turn whose result changed. */
    record Change(String question, int turn, boolean before, boolean after, String reasonBefore, String reasonAfter) {
    }

    /**
     * One report, before and after.
     *
     * @param untouched refusal turns with figures that could not be scored again, as {@code id turn n}
     */
    record Rescored(String report, String model, int questions, int correctBefore, int correctAfter, int turns,
                    int turnsBefore, int turnsAfter, List<Change> changes, List<String> untouched) {

        Rescored {
            changes = List.copyOf(changes);
            untouched = List.copyOf(untouched);
        }
    }

    static Rescored rescore(Path report, ChatEvalSet set) {
        JsonNode root;
        try {
            root = JSON.readTree(Files.readAllBytes(report));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JsonNode run = root.get("run");
        int questions = 0;
        int correctBefore = 0;
        int correctAfter = 0;
        int turns = 0;
        int turnsBefore = 0;
        int turnsAfter = 0;
        List<Change> changes = new ArrayList<>();
        List<String> untouched = new ArrayList<>();
        for (JsonNode q : run.get("questions")) {
            String id = q.get("id").asString();
            Question question = set.questions().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
            boolean allBefore = q.get("turns").size() == q.get("expectedTurns").asInt();
            boolean allAfter = allBefore;
            int index = 0;
            for (JsonNode t : q.get("turns")) {
                boolean before = t.get("score").get("correct").asBoolean();
                boolean after = before;
                JsonNode observed = t.get("observed");
                Turn turn = question == null || index >= question.turns().size() ? null : question.turns().get(index);
                boolean refusalWithFigures = turn != null && turn.expect() == Expect.REFUSAL
                        && !observed.get("answer").isNull() && !t.get("score").get("figures").isEmpty()
                        && !t.get("score").path("limitStopped").asBoolean(false);
                if (refusalWithFigures) {
                    String answer = observed.get("answer").asString();
                    List<String> stored = new ArrayList<>();
                    t.get("score").get("figures").forEach(f -> stored.add(f.asString()));
                    List<String> now = FigureExtractor.extract(answer, List.of()).stream().map(Figure::asWritten)
                            .toList();
                    if (now.equals(stored)) {
                        TurnScore score = ChatEvalScoring.score(turn, shown(observed, answer), List.of());
                        after = score.correct();
                        if (after != before) {
                            changes.add(new Change(id, index + 1, before, after,
                                    t.get("score").get("reason").asString(), score.reason()));
                        }
                    } else {
                        untouched.add(id + " turn " + (index + 1));
                    }
                }
                turns++;
                turnsBefore += before ? 1 : 0;
                turnsAfter += after ? 1 : 0;
                allBefore &= before;
                allAfter &= after;
                index++;
            }
            questions++;
            correctBefore += allBefore ? 1 : 0;
            correctAfter += allAfter ? 1 : 0;
        }
        return new Rescored(report.getFileName().toString().replace(".json", ""), run.get("model").asString(),
                questions, correctBefore, correctAfter, turns, turnsBefore, turnsAfter, changes, untouched);
    }

    private static Shown shown(JsonNode observed, String answer) {
        Set<String> tools = new HashSet<>();
        boolean data = false;
        for (JsonNode tool : observed.get("tools")) {
            if (!tool.get("name").isNull()) {
                tools.add(tool.get("name").asString());
            }
            data |= "OK".equals(tool.get("status").asString());
        }
        JsonNode found = observed.get("citationsFound");
        JsonNode limit = observed.get("limit");
        return new Shown(answer, AnswerSource.valueOf(observed.get("source").asString()), tools,
                found == null || found.isNull() ? null : found.asBoolean(),
                limit == null || limit.isNull() ? null : LimitHit.valueOf(limit.asString()), data);
    }

    /** The reports side by side, then every turn that changed. */
    static String markdown(List<Rescored> reports) {
        StringBuilder md = new StringBuilder("| Report | Model | Questions | Correct, as scored then | Correct, rescored |"
                + " Turns then | Turns rescored |\n|---|---|---:|---:|---:|---:|---:|\n");
        for (Rescored r : reports) {
            md.append("| `").append(r.report()).append("` | ").append(r.model()).append(" | ").append(r.questions())
                    .append(" | ").append(r.correctBefore()).append(" | ").append(r.correctAfter()).append(" | ")
                    .append(r.turnsBefore()).append(" of ").append(r.turns()).append(" | ").append(r.turnsAfter())
                    .append(" of ").append(r.turns()).append(" |\n");
        }
        md.append('\n');
        for (Rescored r : reports) {
            for (Change c : r.changes()) {
                md.append("- `").append(r.report()).append("` ").append(c.question()).append(" turn ").append(c.turn())
                        .append(": ").append(c.before() ? "correct" : "wrong").append(" (").append(c.reasonBefore())
                        .append(") becomes ").append(c.after() ? "correct" : "wrong").append(" (")
                        .append(c.reasonAfter()).append(")\n");
            }
            if (!r.untouched().isEmpty()) {
                md.append("- `").append(r.report()).append("` not scored again (figures depend on labels the report "
                        + "doesn't keep): ").append(String.join(", ", r.untouched())).append('\n');
            }
        }
        return md.toString();
    }
}
