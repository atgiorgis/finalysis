package com.finalysis.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * A recurring series' change from its first to its last charge (Phase 10 step 10-15, docs/plans/phase-10.md §21.4):
 * computed in Java, signed, with its percent of the first charge; and not part of the analytics API's JSON, which is
 * what it was. No database.
 */
class RecurringChangeTest {

    private static RecurringCharge series(String first, String last) {
        return new RecurringCharge(1, "STREAMCO", null, Cadence.MONTHLY, new BigDecimal(first), new BigDecimal(first),
                new BigDecimal(last), false, 12, LocalDate.of(2025, 1, 5), LocalDate.of(2025, 12, 5),
                LocalDate.of(2026, 1, 5), RecurringStatus.ACTIVE);
    }

    @Test
    void theChangeIsTheLastChargeLessTheFirstWithItsPercentOfTheFirst() {
        assertThat(series("9.99", "15.49").changeFromFirst()).isEqualByComparingTo("5.50");
        assertThat(series("9.99", "15.49").changePercentFromFirst()).isEqualByComparingTo("55.1");
        assertThat(series("133.94", "114.65").changeFromFirst()).as("a price that went down is negative")
                .isEqualByComparingTo("-19.29");
        assertThat(series("133.94", "114.65").changePercentFromFirst()).isEqualByComparingTo("-14.4");
        assertThat(series("4.99", "4.99").changeFromFirst()).isEqualByComparingTo("0.00");
        assertThat(series("4.99", "4.99").changePercentFromFirst()).isEqualByComparingTo("0.0");
        assertThat(series("0.00", "5.00").changePercentFromFirst()).as("no percent of nothing").isNull();
        assertThat(series("9.99", "15.49").changeFromFirst().scale()).as("money").isEqualTo(2);
        assertThat(series("9.99", "15.49").changePercentFromFirst().scale()).as("one decimal").isEqualTo(1);
    }

    @Test
    void theAnalyticsApisJsonIsWhatItWas() {
        String json = JsonMapper.builder().build().writeValueAsString(series("9.99", "15.49"));

        assertThat(json).contains("\"firstAmount\"").contains("\"lastAmount\"").doesNotContain("changeFromFirst")
                .doesNotContain("changePercentFromFirst");
    }
}
