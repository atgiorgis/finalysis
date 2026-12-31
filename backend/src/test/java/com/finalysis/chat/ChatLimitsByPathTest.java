package com.finalysis.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.ai.AiPath;
import com.finalysis.ai.AiPrices;
import com.finalysis.ai.OllamaProperties;
import com.finalysis.support.MavenCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;

/**
 * Chat's limits per path and model (Phase 10 step 10-23, docs/plans/phase-10.md §29), read from the files as shipped:
 * Sonnet 4.6 on Cloud has more room (24,000 per call, 80,000 per turn, $0.30 a turn), and everything else keeps the
 * limits sized for a 16,384-token window: the Self-hosted and Local paths, and any other model on Cloud, the 14B on
 * Bedrock included. An entry is keyed by both the path and the model. No model is called.
 */
class ChatLimitsByPathTest {

    private static final String SONNET = ChatSettingsTest.SONNET;
    private static final String OLLAMA_14B = "ministral-3:14b";

    private static ChatProperties shipped() throws Exception {
        return ChatSettingsTest.shipped(Map.of()).bindOrCreate("finalysis.chat", ChatProperties.class);
    }

    private static void assertSmall(ChatProperties limits, String what) {
        assertThat(limits.maxInputTokensPerCall()).as(what).isEqualTo(13_000);
        assertThat(limits.maxInputTokensPerTurn()).as(what).isEqualTo(40_000);
        assertThat(limits.maxTurnCost()).as(what).isEqualByComparingTo("0.15");
    }

    @Test
    void eachPathResolvesToItsOwnLimits() throws Exception {
        ChatProperties shipped = shipped();

        ChatProperties cloud = shipped.on(AiPath.CLOUD, SONNET);
        assertThat(cloud.maxInputTokensPerCall()).isEqualTo(24_000);
        assertThat(cloud.maxInputTokensPerTurn()).isEqualTo(80_000);
        assertThat(cloud.maxTurnCost()).isEqualByComparingTo("0.30");

        assertSmall(shipped.on(AiPath.SELF_HOSTED, OLLAMA_14B), "Self-hosted");
        assertSmall(shipped.on(AiPath.LOCAL, OLLAMA_14B), "Local");
        assertSmall(shipped, "the general limits, unchanged");
        assertSmall(shipped.on(AiPath.OFF, null), "AI off");
        assertSmall(shipped.on(null, null), "the vault locked");
    }

    /** The 14B keeps the small limits wherever it runs: on Bedrock, the evaluations' model, the path is Cloud. */
    @Test
    void anEntryIsKeyedByThePathAndTheModel() throws Exception {
        ChatProperties shipped = shipped();

        assertThat(shipped.cloudModels()).as("one model has limits of its own").containsOnlyKeys(SONNET);
        assertSmall(shipped.on(AiPath.CLOUD, MavenCommand.MINISTRAL), "the 14B on Bedrock");
        assertSmall(shipped.on(AiPath.CLOUD, ChatSettingsTest.HAIKU), "the budget option, Haiku 4.5");
        // the model's id alone is not enough: off Cloud an entry is never read
        assertSmall(shipped.on(AiPath.SELF_HOSTED, SONNET), "Sonnet's id on Self-hosted");
        assertSmall(shipped.on(AiPath.LOCAL, SONNET), "Sonnet's id on Local");
    }

    @Test
    void everyOtherSettingIsOneValueForAllPaths() throws Exception {
        ChatProperties shipped = shipped();
        ChatProperties cloud = shipped.on(AiPath.CLOUD, SONNET);

        assertThat(cloud.maxRounds()).isEqualTo(shipped.maxRounds()).isEqualTo(5);
        assertThat(cloud.maxToolCalls()).isEqualTo(shipped.maxToolCalls()).isEqualTo(8);
        assertThat(cloud.maxOutputTokens()).isEqualTo(shipped.maxOutputTokens()).isEqualTo(1_500);
        assertThat(cloud.maxTurnTime()).isEqualTo(shipped.maxTurnTime());
        assertThat(cloud.maxDailyCost()).as("the daily cap stays").isEqualByComparingTo("1.00");
        assertThat(cloud.retentionDays()).isEqualTo(shipped.retentionDays());
        assertThat(cloud.redactTerms()).isEqualTo(shipped.redactTerms());
        assertThat(cloud.on(AiPath.CLOUD, SONNET)).as("resolving twice changes nothing").isEqualTo(cloud);
    }

    /** The window the Ollama paths ask for is checked against their limits, not Cloud's: 13,000 + 1,500 in 16,384. */
    @Test
    void theOllamaWindowStillHoldsTheSmallLimitsAndWouldNotHoldCloudOnes() throws Exception {
        Binder binder = ChatSettingsTest.shipped(Map.of());
        ChatProperties shipped = binder.bindOrCreate("finalysis.chat", ChatProperties.class);
        int numCtx = binder.bindOrCreate("finalysis.ai.ollama", OllamaProperties.class).numCtx();

        assertThat(numCtx).isEqualTo(16_384);
        ChatStartupCheck.verifyContext(numCtx, shipped.on(AiPath.LOCAL, OLLAMA_14B));
        ChatStartupCheck.verifyContext(numCtx, shipped.on(AiPath.SELF_HOSTED, OLLAMA_14B));
        assertThatThrownBy(() -> ChatStartupCheck.verifyContext(numCtx, shipped.on(AiPath.CLOUD, SONNET)))
                .as("which is why an entry never applies off Cloud").isInstanceOf(IllegalStateException.class);
    }

    /** Sonnet's largest round under its own limits, from the aws profile's prices: it must fit its turn limit. */
    @Test
    void sonnetsLargestRoundFitsItsOwnTurnLimit() throws Exception {
        Binder binder = ChatSettingsTest.shipped(Map.of());
        ChatProperties cloud = binder.bindOrCreate("finalysis.chat", ChatProperties.class).on(AiPath.CLOUD, SONNET);
        AiPrices.Price price = binder.bind("finalysis.ai", AiPrices.class).get().of(SONNET).orElseThrow();

        BigDecimal round = TurnLoop.roundWorstCase(price, cloud.maxInputTokensPerCall(), cloud, true);

        assertThat(round).as("24,000 in at the cache-write price, 1,500 out").isEqualByComparingTo("0.12375");
        assertThat(TurnLoop.roundFits(BigDecimal.ZERO, round, cloud)).isTrue();
        // a whole turn at the per-turn cap, were every token billed at the input price, and five full outputs
        BigDecimal turn = price.cost(cloud.maxInputTokensPerTurn(), (long) cloud.maxRounds() * cloud.maxOutputTokens());
        assertThat(turn).isEqualByComparingTo("0.38775");
        assertThat(turn).as("so the turn cost limit, not the token limit, is what bounds a turn's cost")
                .isGreaterThan(cloud.maxTurnCost());
    }

    @Test
    void aValueLeftOutOfAnEntryIsTheGeneralOne() {
        ChatProperties limits = bind(Map.of("finalysis.chat.cloud-models[some.model-1:0].max-turn-cost", "0.02"));

        ChatProperties model = limits.on(AiPath.CLOUD, "some.model-1:0");
        assertThat(model.maxTurnCost()).as("what -Deval.maxTurnCost sets for the model under evaluation")
                .isEqualByComparingTo("0.02");
        assertThat(model.maxInputTokensPerCall()).isEqualTo(13_000);
        assertThat(model.maxInputTokensPerTurn()).isEqualTo(40_000);
        assertThat(limits.on(AiPath.CLOUD, "another.model").maxTurnCost()).isEqualByComparingTo("0.15");

        // a larger call alone lifts the turn to at least one call
        assertThat(bind(Map.of("finalysis.chat.cloud-models[m].max-input-tokens-per-call", "50000"))
                .on(AiPath.CLOUD, "m").maxInputTokensPerTurn()).isEqualTo(50_000);
        // zero turns the model's turn limit off
        assertThat(bind(Map.of("finalysis.chat.cloud-models[m].max-turn-cost", "0")).on(AiPath.CLOUD, "m")
                .maxTurnCost()).isEqualByComparingTo("0");
    }

    @Test
    void aBadEntryFailsStartup() {
        for (List<String> bad : List.of(List.of("max-input-tokens-per-call", "999"),
                List.of("max-input-tokens-per-call", "200001"), List.of("max-input-tokens-per-turn", "12999"),
                List.of("max-turn-cost", "-0.01"), List.of("max-turn-cost", "0.0000001"))) {
            Map<String, String> values = Map.of("finalysis.chat.cloud-models[m]." + bad.get(0), bad.get(1));
            assertThatThrownBy(() -> new Binder(new org.springframework.boot.context.properties.source
                    .MapConfigurationPropertySource(values)).bind("finalysis.chat", ChatProperties.class))
                    .as(bad.toString()).isInstanceOf(BindException.class)
                    .rootCause().hasMessageContaining("finalysis.chat.cloud-models[m]." + bad.get(0));
        }
    }

    private static ChatProperties bind(Map<String, String> values) {
        return new Binder(new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
                values)).bindOrCreate("finalysis.chat", ChatProperties.class);
    }
}
