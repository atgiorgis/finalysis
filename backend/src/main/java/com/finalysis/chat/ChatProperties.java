package com.finalysis.chat;

import java.math.BigDecimal;
import java.time.Duration;
import com.finalysis.ai.AiPath;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Chat settings ({@code finalysis.chat.*}, docs/plans/phase-6.md §8, §12.4). A bad value fails startup.
 *
 * <p><b>Limits per path and model</b> (Phase 10 step 10-23, docs/plans/phase-10.md §29). The three limits that were
 * sized for a 16,384-token window ({@code max-input-tokens-per-call}, {@code max-input-tokens-per-turn},
 * {@code max-turn-cost}) can be set again for one model on the Cloud path, under {@code cloud-models.<model-id>}.
 * {@link #on} gives the settings a turn runs under: the entry's values when the path is Cloud and the model is
 * listed, these otherwise. So an entry is keyed by both: a model not listed keeps the small limits wherever it runs
 * (the 14B on Bedrock included), and the Self-hosted and Local paths never read an entry. Every other setting is one
 * value for all paths.
 *
 * @param redactTerms              words the user never wants sent (their own name, family names), replaced by
 *                                 {@code [NAME]} in a question; whole words, ignoring case; empty by default
 * @param maxRounds                model calls per turn: tool rounds, the answer and the grounding retry (1–20)
 * @param maxToolCalls             tool calls per turn; further calls get a {@code SKIPPED_LIMIT} result (1–50)
 * @param maxInputTokensPerCall    estimated before each call; the oldest tool results of the turn are cut to fit
 * @param maxInputTokensPerTurn    reported input tokens summed over the turn's calls
 * @param maxOutputTokens          the role's output cap per call; a cut answer is treated as ungrounded
 * @param maxTurnTime              wall time per turn; no round starts after it
 * @param maxTurnCost              estimated dollars per turn, checked before each call with that call's worst case;
 *                                 0 turns it off
 * @param maxDailyCost             estimated dollars per local day over every turn, conversation summary and monthly
 *                                 summary (the usage ledger); 0 turns it off
 * @param retentionDays            a conversation idle this many days is deleted, at startup and daily (§7.4; 1–3650)
 * @param cloudModels              the limits of one model on the Cloud path, by model id; empty by default
 */
@ConfigurationProperties("finalysis.chat")
public record ChatProperties(@DefaultValue List<String> redactTerms,
                             @DefaultValue("5") int maxRounds,
                             @DefaultValue("8") int maxToolCalls,
                             @DefaultValue("13000") int maxInputTokensPerCall,
                             @DefaultValue("40000") int maxInputTokensPerTurn,
                             @DefaultValue("1500") int maxOutputTokens,
                             @DefaultValue("45s") Duration maxTurnTime,
                             @DefaultValue("0.15") BigDecimal maxTurnCost,
                             @DefaultValue("1.00") BigDecimal maxDailyCost,
                             @DefaultValue("90") int retentionDays,
                             @DefaultValue Map<String, ModelLimits> cloudModels) {

    /**
     * One model's limits on the Cloud path; a value left out is the general one.
     *
     * @param maxInputTokensPerCall null for {@code finalysis.chat.max-input-tokens-per-call}
     * @param maxInputTokensPerTurn null for {@code finalysis.chat.max-input-tokens-per-turn}
     * @param maxTurnCost           null for {@code finalysis.chat.max-turn-cost}; 0 turns it off for this model
     */
    public record ModelLimits(Integer maxInputTokensPerCall, Integer maxInputTokensPerTurn, BigDecimal maxTurnCost) {
    }

    @ConstructorBinding
    public ChatProperties {
        redactTerms = redactTerms.stream().filter(term -> term != null && !term.isBlank()).map(String::strip).toList();
        between("max-rounds", maxRounds, 1, 20);
        between("max-tool-calls", maxToolCalls, 1, 50);
        between("max-input-tokens-per-call", maxInputTokensPerCall, 1_000, 200_000);
        between("max-input-tokens-per-turn", maxInputTokensPerTurn, maxInputTokensPerCall, 1_000_000);
        between("max-output-tokens", maxOutputTokens, 100, 8_000);
        if (maxTurnTime == null || maxTurnTime.compareTo(Duration.ofSeconds(5)) < 0
                || maxTurnTime.compareTo(Duration.ofMinutes(10)) > 0) {
            throw new IllegalArgumentException("finalysis.chat.max-turn-time must be between 5s and 10m");
        }
        notNegative("max-turn-cost", maxTurnCost);
        notNegative("max-daily-cost", maxDailyCost);
        between("retention-days", retentionDays, 1, 3650);
        cloudModels = cloudModels == null ? Map.of() : Map.copyOf(cloudModels);
        for (Map.Entry<String, ModelLimits> entry : cloudModels.entrySet()) {
            String name = "cloud-models[" + entry.getKey() + "].";
            ModelLimits model = entry.getValue();
            int perCall = model.maxInputTokensPerCall() == null ? maxInputTokensPerCall
                    : model.maxInputTokensPerCall();
            between(name + "max-input-tokens-per-call", perCall, 1_000, 200_000);
            between(name + "max-input-tokens-per-turn", model.maxInputTokensPerTurn() == null
                    ? Math.max(maxInputTokensPerTurn, perCall) : model.maxInputTokensPerTurn(), perCall, 1_000_000);
            if (model.maxTurnCost() != null) {
                notNegative(name + "max-turn-cost", model.maxTurnCost());
            }
        }
    }

    /** The settings without any model's own limits. */
    public ChatProperties(List<String> redactTerms, int maxRounds, int maxToolCalls, int maxInputTokensPerCall,
                          int maxInputTokensPerTurn, int maxOutputTokens, Duration maxTurnTime, BigDecimal maxTurnCost,
                          BigDecimal maxDailyCost, int retentionDays) {
        this(redactTerms, maxRounds, maxToolCalls, maxInputTokensPerCall, maxInputTokensPerTurn, maxOutputTokens,
                maxTurnTime, maxTurnCost, maxDailyCost, retentionDays, Map.of());
    }

    /**
     * The settings a call on this path to this model runs under: the model's own limits when the path is Cloud and
     * the model is listed in {@code cloud-models}, these otherwise (also while AI is off, when both are null).
     */
    public ChatProperties on(AiPath path, String modelId) {
        ModelLimits model = path == AiPath.CLOUD && modelId != null ? cloudModels.get(modelId) : null;
        if (model == null) {
            return this;
        }
        int perCall = model.maxInputTokensPerCall() == null ? maxInputTokensPerCall : model.maxInputTokensPerCall();
        return new ChatProperties(redactTerms, maxRounds, maxToolCalls, perCall,
                model.maxInputTokensPerTurn() == null ? Math.max(maxInputTokensPerTurn, perCall)
                        : model.maxInputTokensPerTurn(),
                maxOutputTokens, maxTurnTime, model.maxTurnCost() == null ? maxTurnCost : model.maxTurnCost(),
                maxDailyCost, retentionDays, cloudModels);
    }

    /** Whether either cost limit is on; then the main model needs a price (§8). */
    public boolean costLimited() {
        return maxTurnCost.signum() > 0 || maxDailyCost.signum() > 0;
    }

    private static void between(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException("finalysis.chat." + name + " must be between " + min + " and " + max);
        }
    }

    private static void notNegative(String name, BigDecimal value) {
        if (value == null || value.signum() < 0 || value.scale() > 6) {
            throw new IllegalArgumentException("finalysis.chat." + name
                    + " must be at least 0 dollars, with at most 6 decimals (0 turns it off)");
        }
    }
}
