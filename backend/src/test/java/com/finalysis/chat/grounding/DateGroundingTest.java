package com.finalysis.chat.grounding;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.tool.ToolName;
import com.finalysis.chat.tool.view.MerchantTotalsView;
import com.finalysis.chat.tool.view.YearlyTotalsView;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The dates an answer states are checked against the turn (docs/plans/phase-10.md §17.5, parts E1 and E2), on
 * hand-written evidence: the shopping spike of {@link Evidence#shoppingSpike} (alerts for 2026-03 to 2026-08, a
 * purchase on 2026-08-22, the trend of August 2026), a merchant first seen on 2019-06-01 and last on 2026-03-01 in a
 * result over 2024-11 to 2026-10, and yearly rows for 2019 and 2020.
 */
class DateGroundingTest {

    private static Evidence mortgage() {
        Evidence e = new Evidence().question("When did I start paying a mortgage?")
                .context("2026-10-15", "2016-09", "2026-10", "2026-09");
        String row = e.cell("CEDAR RIDGE MORTGAGE PMT");
        return e.result(ToolName.GET_MERCHANT_TOTALS, "{}", new MerchantTotalsView("2024-11", "2026-10", null,
                List.of(new MerchantTotalsView.Merchant(row, "CEDAR RIDGE MORTGAGE PMT", "Housing", "31450.00", 17,
                        "2019-06-01", e.txn(1), "2026-03-01", e.txn(2))),
                new MerchantTotalsView.Combined(e.cell("combined"), "31450.00", 17), "2016-09"));
    }

    private static Evidence years() {
        Evidence e = new Evidence().question("How much did I spend in 2019 and 2020?");
        return e.result(ToolName.GET_YEARLY_TOTALS, "{}", new YearlyTotalsView(2019, 2020, null, null, null,
                List.of(new YearlyTotalsView.Row(e.cell("2019"), 2019, "75196.11", 856, "61000.00", 65, "-14196.11",
                                921, 12),
                        new YearlyTotalsView.Row(e.cell("2020"), 2020, "52000.00", 800, "63000.00", 66, "11000.00",
                                866, 12)),
                new YearlyTotalsView.Total(e.cell("all"), "127196.11", 1656, "124000.00", 131, "-3196.11", 1787),
                2019, 2020, List.of(), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Your first mortgage payment was on June 1, 2019.",
            "The latest one was on 2026-03-01, and the first on 06/01/2019.",
            "Your payments started in June 2019 and the last was in March 2026.",
            "From November 2024 through October 2026 you paid $31,450.00.",
            "Between 2024-11 and 2026-10, and from November 1, 2024 to October 31, 2026, you paid $31,450.00.",
            "In December 2025, a month this result covers, there was a payment.",
            "As of today, October 15, 2026, your data runs from September 2016 to October 2026.",
            "Last month, September 2026, is the latest complete month.",
            "You started in 2019; your data goes back to 2016, and this is so far in 2026.",
            "Compared with last year, 2025, nothing changed."})
    void aDateTheTurnKnowsPassesAtThePrecisionItIsWrittenAt(String answer) {
        AnswerCheck check = mortgage().check(answer);

        assertThat(check.ungroundedDates()).as(answer).isEmpty();
        assertThat(check.ungrounded()).as(answer).isEmpty();
        assertThat(check.grounded()).isTrue();
    }

    @Test
    void anInventedDateIsUngroundedLikeAFigure() {
        AnswerCheck check = mortgage().check("Your first mortgage payment was on July 1, 2019, and the loan was "
                + "refinanced in May 2021. The latest was on March 1, 2026.");

        assertThat(check.grounded()).isFalse();
        assertThat(check.ungroundedDates()).containsExactly("July 1, 2019", "May 2021");
        assertThat(check.ungroundedCount()).isEqualTo(2);
        assertThat(new AnswerGrounding(Evidence.GUARD).retryMessage(check))
                .isEqualTo(AnswerGrounding.DATE_PREFIX + "July 1, 2019; May 2021" + AnswerGrounding.DATE_INSTRUCTION);
    }

    /** A day is that day: the month of a known date does not ground another day of it. */
    @Test
    void aDayIsNotGroundedByItsMonthAndAYearNoDateIsInStaysAFigureWithNothingBehindIt() {
        assertThat(mortgage().check("The first payment was on June 15, 2019.").ungroundedDates())
                .containsExactly("June 15, 2019");
        assertThat(mortgage().check("That was back in 2021.").ungrounded()).extracting(Figure::asWritten)
                .containsExactly("2021");
        assertThat(mortgage().check("It was first seen in mid-2019.").grounded()).isTrue();
    }

    /** §11: "your data goes back further to 2016" and "so far in 2026" each cost a retry (d-s05, d-x08). */
    @Test
    void aYearOfTheContextBlockIsGroundedOnlyWithTheContextBlock() {
        String answer = "Your data goes back to 2016, and this is so far in 2026.";

        assertThat(Evidence.shoppingSpike().context("2026-10-15", "2016-09", "2026-10", "2026-09").check(answer)
                .grounded()).isTrue();
        assertThat(Evidence.shoppingSpike().check(answer).ungrounded()).extracting(Figure::asWritten)
                .as("without the context block's dates 2016 is in nothing this turn has").containsExactly("2016");
    }

    @Test
    void theQuestionsOwnDatesMayBeSaidBack() {
        Evidence e = Evidence.shoppingSpike().question("How much has Netflix gone up since January 2017, or since "
                + "March 5, 2018?");

        assertThat(e.check("Since January 2017, and since March 5, 2018, I can't tell from the data.").grounded())
                .isTrue();
        assertThat(e.check("Since February 2017 I can't tell.").ungroundedDates()).containsExactly("February 2017");
    }

    /** A trend is about the month before, the months of its averages and the same month a year earlier. */
    @Test
    void theMonthsATrendComparesWithAreGroundedByItsMonth() {
        Evidence e = Evidence.shoppingSpike();

        assertThat(e.check("In August 2026 you spent $1,183.67, up from $301.20 in July 2026; the average of May 2026 "
                + "to July 2026 was $244.42, and August 2025 was $198.00. The purchase was on August 22, 2026.")
                .grounded()).isTrue();
        assertThat(e.check("In January 2026 it was lower.").ungroundedDates())
                .as("seven months before the trend's month, and before the alerts' range").containsExactly("January 2026");
    }

    @Test
    void aYearsRowGroundsItsFirstAndLastDayAndMonthAndNoMonthBetween() {
        Evidence e = years();

        assertThat(e.check("From January 1, 2019 to December 31, 2020, that is January 2019 through December 2020, "
                + "you spent $127,196.11.").grounded()).isTrue();
        assertThat(e.check("Most of it was in June 2019.").ungroundedDates()).containsExactly("June 2019");
    }

    @Test
    void datesAndFiguresAreNamedTogetherInOneRetry() {
        AnswerCheck check = mortgage().check("You paid $999.00 since May 2021.");

        assertThat(new AnswerGrounding(Evidence.GUARD).retryMessage(check)).isEqualTo(AnswerGrounding.RETRY_PREFIX
                + "$999.00" + AnswerGrounding.RETRY_INSTRUCTION + AnswerGrounding.DATE_NOTE + "May 2021.");
    }

    /** The Java-built card states the dates of its rows: it has to pass the check it is the fallback of. */
    @Test
    void theRawFiguresCardIsStillGrounded() {
        for (Evidence e : List.of(mortgage(), years(), Evidence.shoppingSpike())) {
            assertThat(e.check(FallbackAnswer.render(e.build())).grounded()).isTrue();
        }
    }
}
