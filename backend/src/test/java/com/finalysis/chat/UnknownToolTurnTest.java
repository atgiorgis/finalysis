package com.finalysis.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.AiPrices;
import com.finalysis.analytics.AnalyticsFixture;
import com.finalysis.chat.BedrockToolCallsTest.ScriptedConverseHttpClient;
import com.finalysis.chat.grounding.AnswerGrounding;
import com.finalysis.chat.outbound.ChatPayloadGuard;
import com.finalysis.chat.outbound.ContextBlockFactory;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.ToolName;
import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.support.ChatIntegrationTest;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.MutableClock;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.messages.Message;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A call to a tool that does not exist (docs/plans/phase-10.md §17.3, part C3; §11, d-y04 and d-y09 on the 14B). The
 * turn loop runs over Spring AI's real Bedrock Converse model with an in-process HTTP client that answers with canned
 * responses and keeps every request ({@link BedrockToolCallsTest}), so what is checked is the request Bedrock would
 * get: it never holds a tool use whose name its tool list doesn't declare, which is what Bedrock answered with a
 * {@code ValidationException} that ended the turn. That refusal itself is read from the run's log, not reproduced:
 * nothing here calls Bedrock. The tools run for real on the analytics fixture.
 */
@ChatIntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnknownToolTurnTest {

    private static final String QUESTION = "How much did I spend in March?";

    private static final String ONLY_AN_INVENTED_TOOL = """
            {"output": {"message": {"role": "assistant", "content": [
                {"toolUse": {"toolUseId": "tooluse_9", "name": "get_spending_by_year", "input": {"year": 2026}}}]}},
             "stopReason": "tool_use",
             "usage": {"inputTokens": 1200, "outputTokens": 40, "totalTokens": 1240},
             "metrics": {"latencyMs": 5}}
            """;

    private static final String AN_INVENTED_TOOL_BESIDE_A_REAL_ONE = """
            {"output": {"message": {"role": "assistant", "content": [
                {"text": "Let me look."},
                {"toolUse": {"toolUseId": "tooluse_1", "name": "get_month_totals", "input": {"month": "2026-03"}}},
                {"toolUse": {"toolUseId": "tooluse_2", "name": "get_spending_by_year", "input": {"year": 2026}}}]}},
             "stopReason": "tool_use",
             "usage": {"inputTokens": 1200, "outputTokens": 40, "totalTokens": 1240},
             "metrics": {"latencyMs": 5}}
            """;

    private static final String ANSWER = """
            {"output": {"message": {"role": "assistant", "content": [{"text": "Here is what I found."}]}},
             "stopReason": "end_turn",
             "usage": {"inputTokens": 1500, "outputTokens": 12, "totalTokens": 1512},
             "metrics": {"latencyMs": 5}}
            """;

    private final ImportTestSupport support;
    private final AnalyticsFixture fixture;
    private final ToolExecutor executor;
    private final AnswerGrounding grounding;
    private final MutableClock clock;
    private final ToolRegistry registry;
    private final OutboundTurnFactory turns;
    private final ContextBlockFactory context;
    private final ChatPayloadGuard guard;
    private final ChatPrompt prompt;

    UnknownToolTurnTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                        ToolExecutor executor, AnswerGrounding grounding, MutableClock clock, ToolRegistry registry,
                        OutboundTurnFactory turns, ContextBlockFactory context, ChatPayloadGuard guard,
                        ChatPrompt prompt) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.fixture = new AnalyticsFixture(support, jdbc, json);
        this.executor = executor;
        this.grounding = grounding;
        this.clock = clock;
        this.registry = registry;
        this.turns = turns;
        this.context = context;
        this.guard = guard;
        this.prompt = prompt;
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
        clock.reset();
    }

    /** One turn of the loop over the Bedrock model, answered from the canned responses. */
    private TurnLoop.Result run(ScriptedConverseHttpClient http) {
        ChatModelClient client = BedrockToolCallsTest.client(BedrockToolCallsTest.model(http), null,
                new AiPrices(Map.of()), null);
        TurnLoop loop = new TurnLoop(client, executor, grounding, new ChatProperties(List.of(), 5, 8, 13_000, 40_000,
                1_500, Duration.ofSeconds(45), BigDecimal.ZERO, BigDecimal.ZERO, 90), clock, registry);
        OutboundTurn turn = turns.start();
        List<Message> messages = prompt.start(guard.check(context.build(turn, LocalDate.of(2026, 10, 15)), turn),
                ChatHistory.NONE, guard.checkText(QUESTION));
        return loop.run(turn, messages, 0, QUESTION, List.of());
    }

    private static List<String> declaredTools(JsonNode request) {
        return request.get("toolConfig").get("tools").valueStream()
                .map(t -> t.get("toolSpec").get("name").stringValue()).toList();
    }

    /** Every block of a kind ({@code toolUse}, {@code toolResult}, {@code text}) in a request's messages, in order. */
    private static List<JsonNode> blocks(JsonNode request, String kind) {
        return request.get("messages").valueStream().flatMap(m -> m.get("content").valueStream())
                .filter(c -> c.has(kind)).map(c -> c.get(kind)).toList();
    }

    @Test
    void anInventedToolAloneIsAnsweredInTextNamingTheToolsThatExist() {
        ScriptedConverseHttpClient http = new ScriptedConverseHttpClient(ONLY_AN_INVENTED_TOOL, ANSWER);

        TurnLoop.Result result = run(http);

        assertThat(result.error()).isNull();
        assertThat(result.source()).as("the turn went on to an answer").isEqualTo(AnswerSource.MODEL);
        assertThat(result.rounds()).isEqualTo(2);
        JsonNode second = http.requests.get(1);
        assertThat(blocks(second, "toolUse")).as("the invented call is not sent back").isEmpty();
        assertThat(blocks(second, "toolResult")).isEmpty();
        // user (the question), assistant (a text, since a message can't be empty), user (the note)
        assertThat(second.get("messages").valueStream().map(m -> m.get("role").stringValue()).toList())
                .containsExactly("user", "assistant", "user");
        List<String> texts = blocks(second, "text").stream().map(JsonNode::stringValue).toList();
        assertThat(texts.get(1)).isEqualTo("I called a tool that does not exist.");
        assertThat(texts.get(2)).startsWith(AnswerGrounding.AUTOMATIC + "you called a tool that does not exist")
                .contains(registry.names()).doesNotContain("get_spending_by_year");
        // the call is still in the turn's record, as an error, and counts as a tool call
        assertThat(result.toolCalls()).isEqualTo(1);
        assertThat(result.evidence().results()).singleElement().satisfies(r -> {
            assertThat(r.outcome().tool()).isNull();
            assertThat(r.outcome().status()).isEqualTo(ToolStatus.INVALID_ARGUMENTS);
        });
    }

    @Test
    void anInventedToolBesideARealOneIsLeftOutAndTheRealOneIsAnswered() {
        ScriptedConverseHttpClient http = new ScriptedConverseHttpClient(AN_INVENTED_TOOL_BESIDE_A_REAL_ONE, ANSWER);

        TurnLoop.Result result = run(http);

        assertThat(result.error()).isNull();
        assertThat(result.source()).isEqualTo(AnswerSource.MODEL);
        JsonNode second = http.requests.get(1);
        assertThat(blocks(second, "toolUse")).extracting(u -> u.get("name").stringValue())
                .as("every tool use in the conversation is one the request declares")
                .containsExactly("get_month_totals").isSubsetOf(declaredTools(second));
        assertThat(blocks(second, "toolUse")).extracting(u -> u.get("toolUseId").stringValue())
                .containsExactly("tooluse_1");
        assertThat(blocks(second, "toolResult")).extracting(r -> r.get("toolUseId").stringValue())
                .as("each tool use has its result, and no result is without its tool use").containsExactly("tooluse_1");
        assertThat(blocks(second, "text")).extracting(JsonNode::stringValue).contains("Let me look.");
        assertThat(result.evidence().results()).extracting(r -> r.outcome().tool(), r -> r.outcome().status())
                .containsExactly(org.assertj.core.api.Assertions.tuple(ToolName.GET_MONTH_TOTALS, ToolStatus.OK),
                        org.assertj.core.api.Assertions.tuple(null, ToolStatus.INVALID_ARGUMENTS));
    }
}
