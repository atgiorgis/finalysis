package com.finalysis.categorize.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.categorize.eval.Edition2Scoring.Miss;
import com.finalysis.categorize.eval.Edition2Scoring.Row;
import com.finalysis.categorize.eval.Edition2Scoring.Score;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The edition 2 categorization score (docs/plans/phase-10.md §14): by transaction and by merchant. */
class Edition2ScoringTest {

    private static Row row(String merchant, String expected, String predicted, String source) {
        return new Row(merchant, true, expected, predicted, source, predicted == null ? "LOW_CONFIDENCE" : null, false);
    }

    @Test
    void transactionsAndMerchantsAreCountedByWhoCategorizedThem() {
        Score score = Edition2Scoring.of(List.of(
                row("HARVEST LANE MARKET", "Groceries", "Groceries", "RULE"),
                row("HARVEST LANE MARKET", "Groceries", "Groceries", "RULE"),
                row("HARVEST LANE MARKET", "Groceries", "Groceries", "RULE"),
                row("FIREFLY CHOPHOUSE", "Dining", "Dining", "AI"),
                row("FIREFLY CHOPHOUSE", "Dining", "Dining", "AI"),
                row("KESTREL SPORTING CO", "Shopping", "Health", "AI"),
                row("LAKESHORE AUTO FINANCE", "Transportation", null, null),
                row("LAKESHORE AUTO FINANCE", "Transportation", null, null),
                new Row("ONLINE TRANSFER TO SAVINGS", true, "Transfer", null, null, null, true),
                new Row("HARVEST LANE MARKET", false, "Refunds & Rebates", "Refunds & Rebates", "RULE", null, false)));

        assertThat(score.transactions().total()).isEqualTo(10);
        assertThat(score.transactions().byRules()).as("three groceries, the linked transfer, the refund").isEqualTo(5);
        assertThat(score.transactions().byAi()).isEqualTo(3);
        assertThat(score.transactions().review()).isEqualTo(2);
        assertThat(score.transactions().wrong()).isEqualTo(1);
        assertThat(score.transactions().correct()).isEqualTo(7);
        assertThat(score.transactions().percent(score.transactions().byRules())).isEqualByComparingTo("50.0");

        // A merchant is its name and a direction: the market's refund is its own merchant.
        assertThat(score.merchants().total()).isEqualTo(6);
        assertThat(score.merchants().byRules()).isEqualTo(3);
        assertThat(score.merchants().byAi()).isEqualTo(2);
        assertThat(score.merchants().review()).isEqualTo(1);
        assertThat(score.merchants().wrong()).isEqualTo(1);
        assertThat(score.merchants().correct()).isEqualTo(4);

        assertThat(score.wrong()).containsExactly(new Miss("KESTREL SPORTING CO", "OUT", "Shopping", "Health", "AI", 1));
        assertThat(score.review()).containsExactly(
                new Miss("LAKESHORE AUTO FINANCE", "OUT", "Transportation", null, "LOW_CONFIDENCE", 2));
    }

    @Test
    void aRuleThatDisagreesWithTheKeyIsWrongAndNamedAsTheRules() {
        Score score = Edition2Scoring.of(List.of(row("SALTMARSH SEAFOOD CO", "Groceries", "Dining", "RULE"),
                row("SALTMARSH SEAFOOD CO", "Groceries", "Dining", "RULE")));

        assertThat(score.transactions().wrong()).isEqualTo(2);
        assertThat(score.merchants().wrong()).isEqualTo(1);
        assertThat(score.wrong()).containsExactly(new Miss("SALTMARSH SEAFOOD CO", "OUT", "Groceries", "Dining", "RULE", 2));
    }
}
