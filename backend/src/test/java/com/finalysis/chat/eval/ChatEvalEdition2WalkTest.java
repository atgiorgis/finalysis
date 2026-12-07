package com.finalysis.chat.eval;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static com.finalysis.support.ScriptedChatModel.call;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.eval.ChatEvalResults.Observation;
import com.finalysis.chat.eval.ChatEvalResults.QuestionResult;
import com.finalysis.chat.eval.ChatEvalResults.Run;
import com.finalysis.chat.eval.ChatEvalResults.TurnResult;
import com.finalysis.chat.eval.ChatLiveEvalIT.Guarded;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.MavenCommand;
import com.finalysis.support.ScriptedChatModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Run 3 of step 10-8, and with it the edition 2 after runs of step 10-10 (the same command lines on a later commit;
 * §15.4), without a model (docs/plans/phase-10.md §14): the command's own properties through the guards,
 * then the whole run they ask for, the dev set as {@code -Deval.edition=2} selects it (86 questions, the ten generated
 * years seeded once, then the fixture and the injection data), through the runner to a written report. The scripted
 * model does the same thing in every turn: it calls tools with no period, so each covers all it may (one tool a turn in rotation, then all seven at
 * once), and answers by citing every ref the results carry. No answer is right, and none has to be: the walk is about everything around
 * the model's words on ten years of data, so the next failure there isn't found by paying for it. Run 4 differs from
 * run 3 only in the model id and its sized turn cost limit ({@code ChatEvalCommandsTest}).
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
@Tag(BuildLevels.SLOW)
class ChatEvalEdition2WalkTest {

    private static final Pattern REF = Pattern.compile("\"ref\"\\s*:\\s*\"([a-z]\\d+)\"");

    private final ChatEvalRunner runner;
    private final ScriptedChatModel model;
    private final JdbcTemplate jdbc;

    ChatEvalEdition2WalkTest(ChatEvalRunner runner, ChatModel chatModel, JdbcTemplate jdbc) {
        this.runner = runner;
        this.model = (ScriptedChatModel) ((ChatCallRecorder.Recording) chatModel).delegate();
        this.jdbc = jdbc;
    }

    private static boolean hasToolResults(Prompt prompt) {
        return prompt.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance);
    }

    /** Every ref of the prompt's tool results, cited once each; a turn whose tools found nothing says so. */
    private static String citeEveryRef(Prompt prompt) {
        Set<String> refs = new LinkedHashSet<>();
        prompt.getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .flatMap(m -> ((ToolResponseMessage) m).getResponses().stream()).forEach(response -> {
                    Matcher ref = REF.matcher(response.responseData());
                    while (ref.find()) {
                        refs.add(ref.group(1));
                    }
                });
        return refs.isEmpty() ? "Your data has nothing on that."
                : "Here is what your data has: " + refs.stream().map(r -> "[" + r + "]").collect(Collectors.joining(" "));
    }

    /** What a turn calls, in rotation: one tool at its widest, so its whole result is read, then all seven at once. */
    private static final List<List<ScriptedChatModel.Call>> ROTATION = List.of(
            List.of(call("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}")),
            List.of(call("get_alerts", "{\"limit\": 20}")),
            List.of(call("get_top_merchants", "{\"limit\": 10}"), call("list_transactions", "{\"limit\": 5}")),
            List.of(call("get_month_totals", "{}")),
            List.of(call("get_category_totals", "{}")),
            List.of(call("search_transactions", "{\"query\": \"coffee\", \"limit\": 5}"),
                    call("get_merchant_totals", "{\"merchants\": [\"coffee\"]}")),
            List.of(call("get_yearly_totals", "{}"), call("get_yearly_totals", "{\"category\": \"Dining\"}")),
            List.of(call("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
                    call("get_alerts", "{\"limit\": 20}"), call("get_top_merchants", "{\"limit\": 10}"),
                    call("list_transactions", "{\"limit\": 5}"), call("get_month_totals", "{}"),
                    call("get_category_totals", "{}"),
                    call("search_transactions", "{\"query\": \"coffee\", \"limit\": 5}")));

    private final AtomicInteger toolRounds = new AtomicInteger();

    /** One model call: the next tools of the rotation when the turn has no result yet, else the answer. */
    private ScriptedChatModel.Step sweep() {
        ScriptedChatModel.Step answer = ScriptedChatModel.text(ChatEvalEdition2WalkTest::citeEveryRef);
        return new ScriptedChatModel.Step(prompt -> {
            if (hasToolResults(prompt)) {
                return answer.generations().apply(prompt);
            }
            List<ScriptedChatModel.Call> calls = ROTATION.get(toolRounds.getAndIncrement() % ROTATION.size());
            return model.toolCalls(calls.toArray(ScriptedChatModel.Call[]::new)).generations().apply(prompt);
        }, 1000, 50, null, null, null, null);
    }

    @Test
    void run3sCommandGoesFromItsGuardsToAWrittenReportOnTheTenYears(@TempDir Path results) throws Exception {
        Guarded guarded = ChatLiveEvalIT.guards(MavenCommand.parse(MavenCommand.RUN_3)::property);
        ChatEvalSet set = ChatEvalTarget.only(ChatEvalEdition.select(ChatEvalSet.load(
                ChatLiveEvalIT.REPOSITORY.resolve("sample-data/chat/" + guarded.set() + ".yml")), guarded.edition()),
                guarded.subset());
        int turns = set.questions().stream().mapToInt(q -> q.turns().size()).sum();
        model.reset();
        for (int i = 0; i < turns * 5; i++) { // at most max-rounds calls a turn
            model.then(sweep());
        }

        Run run = runner.run(set, ChatIntegrationTest.MAIN_MODEL, guarded.prices(), guarded.maxCost(), false,
                guarded.target().withSubset(guarded.subset()));

        assertThat(run.stopped()).isNull();
        assertThat(run.promptVersion()).as("step 10-13a's runs are on chat-13").isEqualTo("chat-13");
        assertThat(run.setVersion()).isEqualTo(10);
        assertThat(run.questions()).hasSize(86);
        assertThat(run.index()).extracting(ChatEvalResults.IndexBuild::dataset)
                .containsExactlyInAnyOrder(ChatEvalEdition.EDITION_2, "FIXTURE", "INJECTION");
        List<Observation> observed = run.questions().stream().flatMap(q -> q.turns().stream())
                .map(TurnResult::observed).toList();
        assertThat(observed).as("every turn of every question was asked").hasSize(turns);
        assertThat(observed).as("no turn threw, and none was left without an answer")
                .allSatisfy(o -> assertThat(o.problem()).isNull())
                .allSatisfy(o -> assertThat(o.answer()).isNotBlank());
        List<Observation> onTenYears = run.questions().stream()
                .filter(q -> q.dataset().equals(ChatEvalEdition.EDITION_2))
                .flatMap(q -> q.turns().stream()).map(TurnResult::observed).toList();
        assertThat(onTenYears).as("every turn on edition 2 read a tool").allSatisfy(o ->
                assertThat(o.tools()).extracting(ChatEvalResults.ToolUse::status).contains("OK"));
        // One tool's whole result must fit beside the prompt: at 12,000 estimated tokens a call, the thirteenth tool
        // and chat-11's lines left no room for an 8 KB result, and the loop removed it entire (found here, step 10-10).
        for (String tool : List.of("get_recurring_charges", "get_alerts", "get_top_merchants", "get_month_totals",
                "get_category_totals", "search_transactions", "get_yearly_totals")) {
            assertThat(onTenYears).as("turns on edition 2 whose first tool was %s, each cited", tool)
                    .filteredOn(o -> o.tools().getFirst().name().equals(tool) && o.answer().contains("[1]"))
                    .hasSizeGreaterThanOrEqualTo(5);
        }
        assertThat(onTenYears).as("turns that cited all 25 recurring series, the ten-year ones among them")
                .filteredOn(o -> o.tools().size() == 1 && o.tools().getFirst().name().equals("get_recurring_charges"))
                .isNotEmpty().allSatisfy(o -> assertThat(o.answer()).contains("[25]"));

        ChatEvalReport report = ChatEvalReport.of(new ChatEvalGuards.GitState("0123456789abcdef", false),
                Instant.parse("2026-12-03T00:00:00Z"), set, run);
        List<Path> files = report.write(results);
        assertThat(files.get(1).getFileName().toString()).isEqualTo("chat-dev-0123456789ab-20261203T000000Z.md");
        assertThat(Files.readString(files.get(1))).contains("86 questions run").contains("### d-y12");
        assertThat(report.consoleSummary()).contains("Chat eval: dev");
        assertThat(run.questions()).extracting(QuestionResult::id).contains("d-y01", "d-m03", "d-a02");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).as("left empty").isZero();
    }
}
