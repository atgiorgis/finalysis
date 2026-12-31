package com.finalysis.chat;

import static com.finalysis.support.ScriptedChatModel.call;
import static com.finalysis.support.ScriptedChatModel.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.AiPath;
import com.finalysis.analytics.AnalyticsFixture;
import com.finalysis.chat.grounding.AnswerGrounding;
import com.finalysis.chat.outbound.ChatPayloadGuard;
import com.finalysis.chat.outbound.ContextBlockFactory;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.outbound.ToolResultWriter;
import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.MutableClock;
import com.finalysis.support.ScriptedChatModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * A turn that needs two full tool results (Phase 10 step 10-23, docs/plans/phase-10.md §29), which on Cloud ended
 * with "it reached the limit on length for one question". Each result here is a real one filled up to the 8 KB cap.
 *
 * <p>Under the limits sized for a 16,384-token window, the two don't fit one call beside the fixed part: before the
 * third call the loop removes the first ({@code CUT}: "call the tool again if you still need it"), the model asks for
 * it again, the other is removed, and the turn's input adds up to the per-turn limit before any call holds both. Under
 * Cloud's limits for the model, the third call holds both and the turn ends with the model's answer.
 *
 * <p>The context's main model is given Sonnet 4.6's shipped limits by its id ({@code ChatLimitsByPathTest} reads the
 * shipped values), so the loop resolves them itself from the path and the model. A scripted model; no AI call.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = {
        "finalysis.chat.cloud-models[" + ChatIntegrationTest.MAIN_MODEL + "].max-input-tokens-per-call=24000",
        "finalysis.chat.cloud-models[" + ChatIntegrationTest.MAIN_MODEL + "].max-input-tokens-per-turn=80000",
        "finalysis.chat.cloud-models[" + ChatIntegrationTest.MAIN_MODEL + "].max-turn-cost=0.30"})
class TurnLoopTwoResultsTest {

    private static final String QUESTION = "How does each month compare, by category?";
    private static final ScriptedChatModel.Call MONTHS = call("get_month_totals",
            "{\"from\": \"2026-01\", \"to\": \"2026-04\"}");
    private static final ScriptedChatModel.Call CATEGORIES = call("get_category_totals", "{\"month\": \"2026-03\"}");

    private final MockMvc mvc;
    private final ImportTestSupport support;
    private final AnalyticsFixture fixture;
    private final ChatModelClient client;
    private final ToolExecutor executor;
    private final AnswerGrounding grounding;
    private final MutableClock clock;
    private final ToolRegistry registry;
    private final OutboundTurnFactory turns;
    private final ContextBlockFactory context;
    private final ChatPayloadGuard guard;
    private final ChatPrompt prompt;
    private final ScriptedChatModel model;
    private final ChatProperties settings;

    TurnLoopTwoResultsTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                           ChatModelClient client, ToolExecutor executor, AnswerGrounding grounding,
                           MutableClock clock, ToolRegistry registry, OutboundTurnFactory turns,
                           ContextBlockFactory context, ChatPayloadGuard guard, ChatPrompt prompt,
                           ScriptedChatModel model, ChatProperties settings) {
        this.mvc = mockMvc;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.fixture = new AnalyticsFixture(support, jdbc, json);
        this.client = client;
        this.executor = fullResults(executor);
        this.grounding = grounding;
        this.clock = clock;
        this.registry = registry;
        this.turns = turns;
        this.context = context;
        this.guard = guard;
        this.prompt = prompt;
        this.model = model;
        this.settings = settings;
    }

    /** The real executor, with every result filled up to the size cap: trailing spaces, so the JSON is unchanged. */
    private static ToolExecutor fullResults(ToolExecutor real) {
        ToolExecutor full = spy(real);
        doAnswer(invocation -> {
            ToolOutcome o = (ToolOutcome) invocation.callRealMethod();
            String json = o.json() + " ".repeat(Math.max(0, ToolResultWriter.MAX_BYTES - o.json().length()));
            return new ToolOutcome(o.tool(), o.status(), json, o.view(), o.rows(), o.millis(), o.dataNotes(),
                    o.shortened());
        }).when(full).execute(any(), any());
        return full;
    }

    @BeforeAll
    void importFixture() throws Exception {
        fixture.load();
    }

    @AfterAll
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    @BeforeEach
    void reset() {
        model.reset();
        clock.reset();
    }

    private TurnLoop.Result run(ChatProperties limits) {
        OutboundTurn turn = turns.start();
        List<Message> start = prompt.start(guard.check(context.build(turn, LocalDate.of(2026, 10, 15)), turn),
                ChatHistory.NONE, guard.checkText(QUESTION));
        return new TurnLoop(client, executor, grounding, limits, clock, registry).run(turn, start, 0, QUESTION,
                List.of());
    }

    /** How many whole 8 KB results a prompt carries. */
    private static long wholeResults(Prompt sent) {
        return sent.getInstructions().stream().filter(m -> m instanceof ToolResponseMessage)
                .flatMap(m -> ((ToolResponseMessage) m).getResponses().stream())
                .filter(r -> r.responseData().length() >= ToolResultWriter.MAX_BYTES).count();
    }

    @Test
    void underCloudLimitsBothResultsReachTheModelAndItAnswers() {
        assertThat(client.path()).isEqualTo(AiPath.CLOUD);
        assertThat(client.modelId()).isEqualTo(ChatIntegrationTest.MAIN_MODEL);
        model.then(model.toolCalls(MONTHS).noUsage(), model.toolCalls(CATEGORIES).noUsage(),
                text("Both results are in front of me.").noUsage());

        TurnLoop.Result result = run(settings);

        assertThat(result.limit()).isNull();
        assertThat(result.source()).isEqualTo(AnswerSource.MODEL);
        assertThat(result.rounds()).isEqualTo(3);
        assertThat(wholeResults(model.prompts().get(2))).as("the answering call holds both results whole")
                .isEqualTo(2);
        assertThat(result.inputForLimits()).as("a call with two results is over the small per-call limit")
                .isLessThanOrEqualTo(80_000);
        System.out.println("Two 8 KB results under Cloud limits: " + result.rounds() + " calls, "
                + result.inputForLimits() + " estimated input tokens of 80,000");
    }

    @Test
    void underThe14BsLimitsTheSameTurnStillStopsOnLength() {
        // the same settings without the model's entry: what the 14B gets on any path, Bedrock included
        ChatProperties small = new ChatProperties(settings.redactTerms(), settings.maxRounds(),
                settings.maxToolCalls(), settings.maxInputTokensPerCall(), settings.maxInputTokensPerTurn(),
                settings.maxOutputTokens(), settings.maxTurnTime(), settings.maxTurnCost(), settings.maxDailyCost(),
                settings.retentionDays());
        assertThat(small.maxInputTokensPerCall()).isEqualTo(13_000);
        assertThat(small.maxInputTokensPerTurn()).isEqualTo(40_000);
        // the model asks for whichever result was removed, as the CUT result tells it to
        model.then(model.toolCalls(MONTHS).noUsage(), model.toolCalls(CATEGORIES).noUsage(),
                model.toolCalls(MONTHS).noUsage(), model.toolCalls(CATEGORIES).noUsage(),
                text("Both results are in front of me.").noUsage());

        TurnLoop.Result result = run(small);

        assertThat(result.limit()).isEqualTo(LimitHit.TOKENS);
        assertThat(result.source()).isEqualTo(AnswerSource.FALLBACK);
        assertThat(model.prompts()).as("no call ever held both results").hasSizeGreaterThanOrEqualTo(3)
                .allSatisfy(sent -> assertThat(wholeResults(sent)).isLessThanOrEqualTo(1));
        assertThat(wholeResults(model.prompts().get(2))).as("the first result was removed before the third call")
                .isEqualTo(1);
        System.out.println("Two 8 KB results under the 14B's limits: stopped on TOKENS before call "
                + (result.rounds() + 1) + ", at " + result.inputForLimits() + " estimated input tokens of 40,000");
    }

    /** Settings shows the limit a question has on the active path and model. */
    @Test
    void theUsageApiShowsTheActiveModelsTurnLimit() throws Exception {
        mvc.perform(get("/api/chat/usage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxTurnCost").value("0.30"))
                .andExpect(jsonPath("$.maxDailyCost").value("1.00"));
    }
}
