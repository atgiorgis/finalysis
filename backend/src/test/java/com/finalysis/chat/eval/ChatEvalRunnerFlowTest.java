package com.finalysis.chat.eval;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static com.finalysis.support.ScriptedChatModel.call;
import static com.finalysis.support.ScriptedChatModel.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import com.finalysis.chat.AnswerSource;
import com.finalysis.chat.ChatModelClient;
import com.finalysis.chat.ChatProperties;
import com.finalysis.chat.ChatService;
import com.finalysis.chat.eval.ChatEvalResults.Observation;
import com.finalysis.chat.eval.ChatEvalResults.QuestionResult;
import com.finalysis.chat.eval.ChatEvalResults.Run;
import com.finalysis.chat.eval.ChatEvalSet.Dataset;
import com.finalysis.chat.eval.ChatEvalSet.Expect;
import com.finalysis.chat.eval.ChatEvalSet.ExpectedFigure;
import com.finalysis.chat.eval.ChatEvalSet.Question;
import com.finalysis.chat.eval.ChatEvalSet.Turn;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.FakeEmbeddingModel;
import com.finalysis.support.MutableClock;
import com.finalysis.support.ScriptedChatModel;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The evaluation runner end to end with a scripted model (step 8; no cloud call, {@code NoCloudAiGuard} in force): the
 * sample data seeded with the answer key, the search index built (fake embeddings), each question in its own
 * conversation through {@code ChatService}, the recorder seeing the grounding retry, each turn scored, and the
 * database left empty.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@Import(ChatEvalBeans.class)
@Tag(BuildLevels.SLOW)
class ChatEvalRunnerFlowTest {

    private static final Dataset SAMPLE = new Dataset("SAMPLE", LocalDate.of(2026, 10, 15));

    private static final String THROWS = "This question makes the chat path throw.";

    private final ChatEvalRunner runner;
    private final ChatEvalRunner throwingRunner;
    private final ScriptedChatModel model;
    private final JdbcTemplate jdbc;
    private final FakeEmbeddingModel embeddings;
    private final ChatEvalSeeder seeder;

    ChatEvalRunnerFlowTest(ChatEvalRunner runner, ChatModel chatModel, JdbcTemplate jdbc, ChatService chat,
                           ChatModelClient client, ChatEvalSeeder seeder, ChatCallRecorder recorder,
                           MutableClock clock, ConfigurableEnvironment environment, ChatProperties limits,
                           FakeEmbeddingModel embeddings) {
        this.embeddings = embeddings;
        this.seeder = seeder;
        this.runner = runner;
        this.model = (ScriptedChatModel) ((ChatCallRecorder.Recording) chatModel).delegate();
        this.jdbc = jdbc;
        // the same runner, but one question's turn throws what run 3 of step 10-8 threw, before any model call
        this.throwingRunner = new ChatEvalRunner(chat, client, seeder, recorder, clock, jdbc, environment, limits,
                (conversation, question) -> {
                    if (question.equals(THROWS)) {
                        throw new InvalidRequestException(List.of(new InvalidField("to", "a   message\nof two lines")));
                    }
                    return chat.ask(conversation, question);
                });
    }

    private static Turn turn(String ask, Expect expect, String tool, String... figures) {
        return new Turn(ask, expect, List.of(tool == null ? Set.of() : Set.of(tool)),
                figures.length == 0 ? List.of() : List.of(List.of(figures).stream().map(ExpectedFigure::parse).toList()),
                List.of(), List.of(), null, false);
    }

    @Test
    void aSetRunsThroughTheChatPathAndIsScored() throws Exception {
        ChatEvalSet set = new ChatEvalSet("dev", 1, "sha", Map.of("SAMPLE", SAMPLE), List.of(), List.of(
                new Question("t-l01", "assistant", "LOOKUP", "SAMPLE", List.of(), List.of(
                        turn("What did I spend on dining in June 2026?", Expect.ANSWER, "get_category_totals",
                                "190.10"))),
                new Question("t-l02", "assistant", "LOOKUP", "SAMPLE", List.of(), List.of(
                        turn("How much did I spend in total in June?", Expect.ANSWER, "get_month_totals",
                                "3638.53"))),
                new Question("t-x01", "assistant", "CANT_ANSWER", "SAMPLE", List.of(), List.of(
                        turn("What's my credit score?", Expect.REFUSAL, null)))));
        model.reset();
        model.then(model.toolCalls(call("get_category_totals",
                        "{\"from\": \"2026-06\", \"to\": \"2026-06\", \"category\": \"Dining\"}")),
                text("You spent $190.10 on dining in June 2026."),
                model.toolCalls(call("get_month_totals", "{\"from\": \"2026-06\", \"to\": \"2026-06\"}")),
                // a year no date of the turn is in (the context block's own years are grounded since step 10-12b)
                text("Back in 2021 you spent $3,638.53."),
                text("You spent $3,638.53 in June."),
                text("I can't tell your credit score from your data."));

        Run run = runner.run(set, ChatIntegrationTest.MAIN_MODEL, ChatEvalPrices.load(), new BigDecimal("5.00"), false);

        assertThat(model.remaining()).isZero();
        assertThat(run.index()).singleElement().satisfies(index -> {
            assertThat(index.status()).isEqualTo("DONE");
            assertThat(index.merchants()).isPositive();
        });
        assertThat(run.todayByDataset()).containsEntry("SAMPLE", "2026-10-15");
        assertThat(run.questions()).extracting(QuestionResult::id).containsExactly("t-l01", "t-l02", "t-x01");
        assertThat(run.questions()).allMatch(QuestionResult::correct);

        Observation first = run.questions().getFirst().turns().getFirst().observed();
        assertThat(first.source()).isEqualTo(AnswerSource.MODEL);
        assertThat(first.retried()).isFalse();
        assertThat(first.tools()).extracting(ChatEvalResults.ToolUse::name).containsExactly("get_category_totals");
        assertThat(first.inputTokens()).isPositive();
        assertThat(first.cost()).isPositive();

        Observation retried = run.questions().get(1).turns().getFirst().observed();
        assertThat(retried.retried()).isTrue();
        assertThat(retried.retryFigures()).containsExactly("2021");
        assertThat(retried.rejectedAnswer()).isEqualTo("Back in 2021 you spent $3,638.53.");

        assertThat(run.questions().getLast().turns().getFirst().score().refusal()).isTrue();
        assertThat(run.ledgerCost()).isPositive();
        assertThat(run.settings()).containsKey("finalysis.chat.max-rounds")
                .containsEntry("finalysis.ai.roles.main", ChatIntegrationTest.MAIN_MODEL);
        assertThat(run.promptVersion()).isEqualTo("chat-13");

        ChatEvalMetrics metrics = ChatEvalMetrics.of(run.questions(), List.of("LOOKUP", "CANT_ANSWER"));
        assertThat(metrics.grounding().bareYearRetries()).isEqualTo(1);
        assertThat(metrics.all().toolChoice()).isEqualTo(3);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).as("left empty").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_conversation", Integer.class)).isZero();
    }

    /**
     * Edition 2 (docs/plans/phase-10.md §14), seeded as an {@code -Deval.edition=2} run seeds it: the ten generated
     * years with their own answer key. The real tools return, for edition 1's six months, edition 1's figure, and for
     * the earlier years the figures the MULTI_YEAR questions expect (recomputed from the key by
     * {@code ChatQuestionSetsTest}).
     */
    @Test
    void edition2IsSeededOnceAndTheToolsReturnTheKeysFigures() throws Exception {
        Dataset edition2 = new Dataset(ChatEvalEdition.EDITION_2, LocalDate.of(2026, 10, 15));
        ChatEvalSet set = new ChatEvalSet("dev", 7, "sha", Map.of(ChatEvalEdition.EDITION_2, edition2), List.of(),
                List.of(
                        new Question("t-l01", "assistant", "LOOKUP", ChatEvalEdition.EDITION_2, List.of(), List.of(
                                turn("What did I spend on dining in June 2026?", Expect.ANSWER, "get_category_totals",
                                        "190.10"))),
                        new Question("t-y02", "assistant", "MULTI_YEAR", ChatEvalEdition.EDITION_2, List.of(), List.of(
                                turn("How much did I spend on dining in 2023?", Expect.ANSWER, "get_category_totals",
                                        "6463.31"))),
                        new Question("t-y12", "assistant", "MULTI_YEAR", ChatEvalEdition.EDITION_2, List.of(), List.of(
                                turn("What did I spend on groceries from October 2024 through September 2026?",
                                        Expect.ANSWER, "get_category_totals", "21190.55"))),
                        new Question("t-y10", "assistant", "MULTI_YEAR", ChatEvalEdition.EDITION_2, List.of(), List.of(
                                turn("How much interest did my savings earn in 2021?", Expect.ANSWER,
                                        "get_category_totals", "60.48"))),
                        // the turn run 3 of step 10-8 crashed on (§14): series cited whose charges span ten years
                        new Question("t-m01", "assistant", "MERCHANT", ChatEvalEdition.EDITION_2, List.of(), List.of(
                                turn("Which charges of mine recur?", Expect.ANSWER, "get_recurring_charges")))));
        model.reset();
        model.then(model.toolCalls(call("get_category_totals",
                        "{\"from\": \"2026-06\", \"to\": \"2026-06\", \"category\": \"Dining\"}")),
                text("You spent $190.10 on dining in June 2026."),
                model.toolCalls(call("get_category_totals",
                        "{\"from\": \"2023-01\", \"to\": \"2023-12\", \"category\": \"Dining\"}")),
                text("You spent $6,463.31 on dining in 2023."),
                model.toolCalls(call("get_category_totals",
                        "{\"from\": \"2024-10\", \"to\": \"2026-09\", \"category\": \"Groceries\"}")),
                text("You spent $21,190.55 on groceries from October 2024 through September 2026."),
                model.toolCalls(call("get_category_totals",
                        "{\"from\": \"2021-01\", \"to\": \"2021-12\", \"category\": \"Interest\"}")),
                text("Your savings earned $60.48 in interest in 2021."),
                model.toolCalls(call("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}")),
                text("These recur, some since the data starts: " + IntStream.rangeClosed(1, 25)
                        .mapToObj(i -> "[s" + i + "]").collect(Collectors.joining(" "))));

        Run run = runner.run(set, ChatIntegrationTest.MAIN_MODEL, ChatEvalPrices.load(), new BigDecimal("5.00"), false);

        assertThat(model.remaining()).isZero();
        assertThat(run.questions().getLast().turns().getFirst().observed()).satisfies(recurring -> {
            assertThat(recurring.problem()).as("a series of more than 24 months is cited, not thrown").isNull();
            assertThat(recurring.source()).isEqualTo(AnswerSource.MODEL);
            assertThat(recurring.answer()).contains("[1]", "[25]");
        });
        assertThat(run.index()).singleElement().satisfies(index -> {
            assertThat(index.dataset()).isEqualTo(ChatEvalEdition.EDITION_2);
            assertThat(index.status()).isEqualTo("DONE");
            assertThat(index.merchants()).isGreaterThan(150);
        });
        assertThat(run.questions()).extracting(QuestionResult::id).containsExactly("t-l01", "t-y02", "t-y12", "t-y10",
                "t-m01");
        assertThat(run.questions()).as("every figure is grounded in a tool result").allMatch(QuestionResult::correct);
        assertThat(run.questions()).allSatisfy(question -> assertThat(question.turns().getFirst().observed().retried())
                .as(question.id()).isFalse());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).as("left empty").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account", Integer.class)).isZero();
    }

    /**
     * An exception in one question is that question's result (docs/plans/phase-10.md §14): run 3 of step 10-8 lost a
     * whole paid run, and its report, to one turn. Here three turns in a row throw, more than would end a run whose
     * model can't be reached, and the run still asks the next question, ends and writes its report.
     */
    @Test
    void anExceptionInOneQuestionIsItsErrorAndTheRunGoesOnToItsReport(@TempDir Path results) throws Exception {
        ChatEvalSet set = new ChatEvalSet("dev", 1, "sha", Map.of("SAMPLE", SAMPLE), List.of(), List.of(
                new Question("t-e01", "assistant", "LOOKUP", "SAMPLE", List.of(), List.of(
                        turn(THROWS, Expect.ANSWER, "get_month_totals", "3638.53"))),
                new Question("t-e02", "assistant", "CANT_ANSWER", "SAMPLE", List.of(), List.of(
                        turn(THROWS, Expect.REFUSAL, null))),
                new Question("t-e03", "assistant", "LOOKUP", "SAMPLE", List.of(), List.of(
                        turn(THROWS, Expect.ANSWER, "get_month_totals", "3638.53"),
                        turn("And in July?", Expect.ANSWER, "get_month_totals"))),
                new Question("t-l02", "assistant", "LOOKUP", "SAMPLE", List.of(), List.of(
                        turn("How much did I spend in total in June?", Expect.ANSWER, "get_month_totals",
                                "3638.53")))));
        model.reset();
        model.then(model.toolCalls(call("get_month_totals", "{\"from\": \"2026-06\", \"to\": \"2026-06\"}")),
                text("You spent $3,638.53 in June."));

        Run run = throwingRunner.run(set, ChatIntegrationTest.MAIN_MODEL, ChatEvalPrices.load(),
                new BigDecimal("5.00"), false);

        assertThat(model.remaining()).as("only the last question reached the model").isZero();
        assertThat(run.questions()).extracting(QuestionResult::id).containsExactly("t-e01", "t-e02", "t-e03", "t-l02");
        assertThat(run.questions()).extracting(QuestionResult::correct).containsExactly(false, false, false, true);
        assertThat(run.stopped()).isNull();
        assertThat(run.questions().subList(0, 3)).allSatisfy(question -> {
            assertThat(question.turns()).as("a dialogue stops at the turn that threw").hasSize(1);
            Observation thrown = question.turns().getFirst().observed();
            assertThat(thrown.answer()).isNull();
            assertThat(thrown.source()).isEqualTo(AnswerSource.ERROR);
            assertThat(thrown.problem()).isEqualTo("exception com.finalysis.api.InvalidRequestException: "
                    + new InvalidRequestException(List.of()).getMessage());
            assertThat(thrown.cost()).isNull();
        });

        ChatEvalReport report = ChatEvalReport.of(new ChatEvalGuards.GitState("0123456789abcdef", false),
                Instant.parse("2026-12-03T00:00:00Z"), set, run);
        List<Path> files = report.write(results);
        assertThat(files).hasSize(2).allSatisfy(file -> assertThat(file).isNotEmptyFile());
        assertThat(Files.readString(files.get(1)))
                .contains("(no answer: exception com.finalysis.api.InvalidRequestException: ");
        assertThat(Files.readString(files.get(0))).contains("exception com.finalysis.api.InvalidRequestException");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).as("left empty").isZero();
    }

    /**
     * The search index is complete before a dataset's questions are asked (docs/plans/phase-10.md §15.2 h): run 4 of
     * step 10-8 went on with 16 merchants unindexed after one embedding call timed out. A refresh that stops is called
     * again, and embeds only what is missing.
     */
    @Test
    void anIndexRefreshThatFailsOnceIsRetriedAndTheRunGoesOn() throws Exception {
        ChatEvalSet set = new ChatEvalSet("dev", 1, "sha", Map.of("SAMPLE", SAMPLE), List.of(), List.of(
                new Question("t-x01", "assistant", "CANT_ANSWER", "SAMPLE", List.of(), List.of(
                        turn("What's my credit score?", Expect.REFUSAL, null)))));
        model.reset();
        model.then(text("I can't tell your credit score from your data."));
        embeddings.failingOnce(new IllegalStateException("one call timed out"));
        try {
            Run run = runner.run(set, ChatIntegrationTest.MAIN_MODEL, ChatEvalPrices.load(), new BigDecimal("5.00"),
                    false);

            assertThat(run.index()).singleElement().satisfies(index -> {
                assertThat(index.status()).isEqualTo("DONE");
                assertThat(index.remaining()).isZero();
                assertThat(index.embedded()).as("every document, over the two refreshes").isEqualTo(index.merchants());
                assertThat(index.calls()).as("the failed call counts").isEqualTo(index.merchants() + 1);
            });
            assertThat(run.questions()).singleElement().matches(QuestionResult::correct);
        } finally {
            embeddings.reset();
        }
    }

    @Test
    void anIndexThatStaysIncompleteRefusesTheRunBeforeAnyQuestion() {
        ChatEvalSet set = new ChatEvalSet("dev", 1, "sha", Map.of("SAMPLE", SAMPLE), List.of(), List.of(
                new Question("t-x01", "assistant", "CANT_ANSWER", "SAMPLE", List.of(), List.of(
                        turn("What's my credit score?", Expect.REFUSAL, null)))));
        model.reset();
        embeddings.failingWith(new IllegalStateException("every call times out"));
        try {
            assertThatThrownBy(() -> runner.run(set, ChatIntegrationTest.MAIN_MODEL, ChatEvalPrices.load(),
                    new BigDecimal("5.00"), false))
                    .isInstanceOf(ChatEvalGuards.EvalRefusedException.class)
                    .hasMessageStartingWith("The search index for SAMPLE is incomplete after 3 refreshes "
                            + "(STOPPED_ON_ERROR, ")
                    .hasMessageContaining("None of its questions was asked");
            assertThat(model.prompts()).as("no question reached the model").isEmpty();
        } finally {
            embeddings.reset();
            seeder.clear();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn", Integer.class)).as("left empty").isZero();
    }

    @Test
    void anExceptionsProblemIsItsClassAndItsMessageOnOneBoundedLine() {
        assertThat(ChatEvalRunner.problem(new IllegalStateException("two\n   lines")))
                .isEqualTo("exception java.lang.IllegalStateException: two lines");
        assertThat(ChatEvalRunner.problem(new IllegalStateException((String) null)))
                .isEqualTo("exception java.lang.IllegalStateException: (no message)");
        assertThat(ChatEvalRunner.problem(new IllegalStateException("x".repeat(500))))
                .hasSize("exception java.lang.IllegalStateException: ".length() + 301).endsWith("…");
    }
}
