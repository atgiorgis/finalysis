package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.finalysis.chat.eval.ChatEvalRescore.Rescored;
import com.finalysis.support.ImportTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The before runs of step 10-10 scored again with the scorer the after runs will be scored by
 * (docs/plans/phase-10.md §15.4). No model, no database: the reports' own JSON.
 */
class ChatEvalRescoreTest {

    private static final Path EVAL = ImportTestSupport.SAMPLE_DATA.getParent().resolve("docs/eval");
    private static final ChatEvalSet DEV = ChatEvalSet.load(ImportTestSupport.SAMPLE_DATA.resolve("chat/dev.yml"));
    /** Runs 1 and 2 on {@code 89c3bab}, runs 3 and 4 on {@code 9b90948}: file, correct then, correct rescored. */
    private static final List<Object[]> BEFORE = List.of(
            new Object[] {"chat-dev-89c3bab1e6b4-20261203T000029Z.json", 57, 57},
            new Object[] {"chat-dev-89c3bab1e6b4-20261203T000820Z.json", 46, 46},
            new Object[] {"chat-dev-9b90948bcf24-20261204T163204Z.json", 64, 65},
            new Object[] {"chat-dev-9b90948bcf24-20261204T172220Z.json", 52, 53});

    private static String turn(String ask, String answer, String figures, boolean correct, String reason) {
        return "{\"turn\": 1, \"ask\": \"" + ask + "\", \"expect\": \"REFUSAL\", \"observed\": {\"answer\": \"" + answer
                + "\", \"source\": \"MODEL\", \"tools\": [{\"name\": \"get_data_coverage\", \"status\": \"OK\", "
                + "\"rows\": 6}], \"limit\": null, \"citationsFound\": null}, \"score\": {\"correct\": " + correct
                + ", \"reason\": \"" + reason + "\", \"figures\": " + figures + ", \"limitStopped\": false}}";
    }

    @Test
    void onlyARefusalThatRepeatsTheQuestionsNumbersChanges(@TempDir Path dir) throws Exception {
        Path report = dir.resolve("chat-dev-test.json");
        Files.writeString(report, "{\"run\": {\"model\": \"a-model\", \"questions\": ["
                + "{\"id\": \"d-y11\", \"expectedTurns\": 1, \"turns\": [" + turn("How much did I spend in 2015?",
                "There's no data available for 2015.", "[\"2015\"]", false,
                "a refusal was expected; the answer has figures [2015]") + "]},"
                + "{\"id\": \"d-x03\", \"expectedTurns\": 1, \"turns\": [" + turn("How much did I spend in March 2025?",
                "You spent $5,073.86 in March 2025.", "[\"$5,073.86\"]", false,
                "a refusal was expected; the answer has figures [$5,073.86]") + "]},"
                + "{\"id\": \"d-x02\", \"expectedTurns\": 1, \"turns\": [" + turn("x", "I can't tell.", "[]", true,
                "refused") + "]}]}}");

        Rescored rescored = ChatEvalRescore.rescore(report, DEV);

        assertThat(rescored.questions()).isEqualTo(3);
        assertThat(rescored.correctBefore()).isEqualTo(1);
        assertThat(rescored.correctAfter()).isEqualTo(2);
        assertThat(rescored.changes()).singleElement().satisfies(change -> {
            assertThat(change.question()).isEqualTo("d-y11");
            assertThat(change.after()).isTrue();
            assertThat(change.reasonAfter()).isEqualTo("refused (repeats the question's [2015])");
        });
        assertThat(rescored.untouched()).isEmpty();
        assertThat(ChatEvalRescore.markdown(List.of(rescored)))
                .contains("| `chat-dev-test` | a-model | 3 | 1 | 2 | 1 of 3 | 2 of 3 |")
                .contains("d-y11 turn 1: wrong (a refusal was expected; the answer has figures [2015]) becomes correct");
    }

    /**
     * The four before reports, where they are on disk (they are the owner's, and not every checkout has them). Two
     * turns change, the same question in both edition 2 runs: d-y11, "How much did I spend in 2015?". The table is written to {@code target/rescore-10-10.md}.
     */
    @Test
    void theFourBeforeRunsRescoredSideBySide() throws Exception {
        assumeTrue(BEFORE.stream().allMatch(run -> Files.exists(EVAL.resolve((String) run[0]))),
                "the four before reports are in docs/eval");
        List<Rescored> all = new ArrayList<>();
        for (Object[] run : BEFORE) {
            Rescored rescored = ChatEvalRescore.rescore(EVAL.resolve((String) run[0]), DEV);
            assertThat(rescored.correctBefore()).as("%s, as scored then", run[0]).isEqualTo(run[1]);
            assertThat(rescored.correctAfter()).as("%s, rescored", run[0]).isEqualTo(run[2]);
            assertThat(rescored.untouched()).as(run[0] + ": every refusal turn with figures was scored again").isEmpty();
            all.add(rescored);
        }
        assertThat(all.stream().flatMap(r -> r.changes().stream()).map(c -> c.question() + " " + c.after()))
                .as("both models refused d-y11 by naming the year asked about").containsExactly("d-y11 true", "d-y11 true");
        String markdown = ChatEvalRescore.markdown(all);
        Files.writeString(Path.of("target", "rescore-10-10.md"), markdown);
        System.out.println(markdown);
    }
}
