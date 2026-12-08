package com.finalysis.analytics;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.finalysis.api.ApiMoney;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One monthly series (ANA-07, docs/plans/phase-5.md §6.4, §6.5): an account and cleaned merchant's latest run of at
 * least {@code min-occurrences} charges. Amounts are magnitudes, positive = money out (§4).
 *
 * @param merchant         the cleaned merchant, exactly as stored
 * @param category         the category of most of its charges (ties: the latest charge's); null when that is none
 * @param typicalAmount    the median charge ({@code percentile_disc(0.5)}: an actual charge, the lower middle one of an
 *                         even count), so it can lag a recent price change; see {@code lastAmount}
 * @param firstAmount      the first charge of the run (step 10-10), so a price over the years is this beside
 *                         {@code lastAmount}
 * @param lastAmount       the latest charge
 * @param fixedPrice       the last {@code stable-count} + 1 charges are equal (variable bills are listed with false)
 * @param occurrences      charges in the run
 * @param nextExpectedDate {@code lastDate} plus one calendar month: a projection, compared with nothing in Phase 5
 * @param status           {@code ACTIVE} while {@code lastDate} is at most {@code active-days} before the account's last
 *                         covered day and the account is open: a series ends with its account (step 10-10; once
 *                         {@code closed_on} is set the last covered day never moves, so its bills would stay ACTIVE)
 */
public record RecurringCharge(long accountId, String merchant, CategoryRef category, Cadence cadence,
                              @ApiMoney BigDecimal typicalAmount, @ApiMoney BigDecimal firstAmount,
                              @ApiMoney BigDecimal lastAmount, boolean fixedPrice,
                              int occurrences, LocalDate firstDate, LocalDate lastDate, LocalDate nextExpectedDate,
                              RecurringStatus status) {

    /**
     * How the charge changed over the run (Phase 10 step 10-15, docs/plans/phase-10.md §21.4): the latest charge
     * less the first, signed money, so a price that went up is positive. Computed here so that "how much has it gone
     * up" is a figure the app returns, never one a model subtracts. Not part of the API's JSON.
     */
    @JsonIgnore
    public BigDecimal changeFromFirst() {
        return lastAmount.subtract(firstAmount);
    }

    /** That change as a percent of the first charge, one decimal; null when the first charge was 0. */
    @JsonIgnore
    public BigDecimal changePercentFromFirst() {
        return Arithmetic.percent(changeFromFirst(), firstAmount);
    }
}
