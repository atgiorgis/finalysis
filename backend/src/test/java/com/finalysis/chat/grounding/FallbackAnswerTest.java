package com.finalysis.chat.grounding;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.chat.LimitHit;
import com.finalysis.chat.tool.ToolName;
import com.finalysis.chat.tool.view.FlowView;
import com.finalysis.chat.tool.view.TransactionsView;
import com.finalysis.chat.tool.view.TxnView;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The Java-built fallback (docs/plans/phase-6.md §5.5, §18 decision 4). Every tool's template is also run on real
 * results in {@code CitationTest}.
 */
class FallbackAnswerTest {

    @Test
    void oneLinePerRowWithItsRef() {
        String fallback = FallbackAnswer.render(Evidence.shoppingSpike().build());

        assertThat(fallback).isEqualTo("""
                I couldn't confirm every figure in my answer, so here is what the data returned:
                - Category spike · August 2026 · Shopping · observed 1,183.67 · threshold 366.63 [a1]
                - Shopping · August 2026 · spent 1,183.67 · previous month 301.20 · change from previous month 882.47 \
                (293.0%) · three-month average 244.42, difference from it 939.25 · six-month average 230.10, \
                difference from it 953.57 [c1]""");
    }

    /** Nothing in it was computed or invented: it passes the same grounding check as a model's answer would. */
    @Test
    void theFallbackIsItselfGrounded() {
        Evidence e = Evidence.shoppingSpike();

        AnswerCheck check = e.check(FallbackAnswer.render(e.build()));

        assertThat(check.grounded()).isTrue();
        assertThat(check.dropped()).isZero();
        assertThat(check.markers()).extracting(CitationMarkers.Marker::ref).containsExactly("a1", "c1");
    }

    @Test
    void withoutResultsItSaysSo() {
        assertThat(FallbackAnswer.render(new Evidence().build())).isEqualTo("I can't answer that from your data.");
        assertThat(FallbackAnswer.render(new Evidence().error(ToolName.GET_TRENDS, "{}").build()))
                .isEqualTo("I can't answer that from your data.");
    }

    /** Step 8d: a turn a limit stopped before any data says which limit, not that the data can't answer. */
    @ParameterizedTest
    @EnumSource(LimitHit.class)
    void aLimitBeforeAnyDataSaysWhichLimit(LimitHit limit) {
        String shown = FallbackAnswer.render(new Evidence().build(), limit);

        assertThat(shown).startsWith("I stopped before getting any data from your records: this question reached the ")
                .doesNotContain("can't answer");
        assertThat(FigureExtractor.extract(shown)).isEmpty();
        assertThat(FallbackAnswer.render(new Evidence().build(), LimitHit.COST)).contains("the cost limit");
        assertThat(FallbackAnswer.render(new Evidence().build(), LimitHit.TIME)).contains("the time limit");
        // with data, the rows are shown as before, whatever the limit
        assertThat(FallbackAnswer.render(Evidence.shoppingSpike().build(), limit))
                .isEqualTo(FallbackAnswer.render(Evidence.shoppingSpike().build()));
    }

    /**
     * Step 10-12a (docs/plans/phase-10.md §17.2): the years without any transaction are one line, as spans, with no
     * marker; the years with figures keep their line and marker. The real results are in {@code HandCheckFindingsTest}.
     */
    @Test
    void yearsWithoutTransactionsAreOneLineAsSpans() {
        Evidence e = new Evidence();
        java.util.function.BiFunction<Integer, Integer, com.finalysis.chat.tool.view.YearlyTotalsView.Row> year =
                (y, count) -> new com.finalysis.chat.tool.view.YearlyTotalsView.Row(e.cell("y" + y), y,
                        count == 0 ? "0.00" : "120.00", count, "0.00", 0, count == 0 ? "0.00" : "-120.00", count,
                        12);
        e.result(ToolName.GET_YEARLY_TOTALS, "{}", new com.finalysis.chat.tool.view.YearlyTotalsView(2016, 2022, null,
                null, "STREAMCO", List.of(year.apply(2016, 0), year.apply(2017, 12), year.apply(2018, 0),
                        year.apply(2019, 0), year.apply(2020, 0), year.apply(2021, 12), year.apply(2022, 0)),
                new com.finalysis.chat.tool.view.YearlyTotalsView.Total(e.cell("all"), "240.00", 24, "0.00", 0, "-240.00",
                        24),
                null, null, List.of(), null));

        assertThat(FallbackAnswer.render(e.build()).lines().skip(1)).containsExactly(
                "- 2017 · STREAMCO · spent 120.00 in 12 transactions · received 0.00 · net -120.00 [c2]",
                "- 2021 · STREAMCO · spent 120.00 in 12 transactions · received 0.00 · net -120.00 [c6]",
                "- STREAMCO · no transactions 2016, 2018 to 2020, 2022",
                "- 2016 to 2022 in total · STREAMCO · spent 240.00 in 24 transactions · received 0.00 · net -240.00 "
                        + "[c8]");
        assertThat(e.check(FallbackAnswer.render(e.build())).grounded()).isTrue();
    }

    /**
     * Step 10-15 (docs/plans/phase-10.md §21.4): a series' change from its first to its last amount is printed as the
     * tool computed it, and grounded; a series whose price never changed prints none.
     */
    @Test
    void aRecurringSeriesPrintsItsChangeFromTheFirstAmount() {
        Evidence e = new Evidence();
        e.result(ToolName.GET_RECURRING_CHARGES, "{\"status\": \"ALL\", \"limit\": 25}",
                new com.finalysis.chat.tool.view.RecurringView(null, "ALL", List.of(
                        new com.finalysis.chat.tool.view.RecurringView.Series(e.cell("netflix"), "NETFLIX.COM",
                                "CARD-1", "Subscriptions", "MONTHLY", "13.99", "9.99", "15.49", "5.50", "55.1",
                                false, 120, "2016-10-05", "2026-09-05", "2026-10-05", "ACTIVE"),
                        new com.finalysis.chat.tool.view.RecurringView.Series(e.cell("gym"), "FIXTURE GYM",
                                "CARD-1", "Health", "MONTHLY", "30.00", "30.00", "30.00", "0.00", "0.0", true, 12,
                                "2025-10-01", "2026-09-01", "2026-10-01", "ACTIVE")), false));

        List<String> lines = FallbackAnswer.render(e.build()).lines().toList();

        assertThat(lines.get(1)).startsWith("- NETFLIX.COM · CARD-1 · first 9.99 · typical 13.99 · last 15.49 · "
                + "change 5.50 (55.1%) · 120 charges");
        assertThat(lines.get(2)).startsWith("- FIXTURE GYM · CARD-1 · first 30.00 · typical 30.00 · last 30.00 · "
                + "12 charges");
        assertThat(e.check(FallbackAnswer.render(e.build())).grounded()).isTrue();
    }

    @Test
    void longResultsAreCut() {
        Evidence e = new Evidence();
        List<TxnView> txns = IntStream.rangeClosed(1, 24).mapToObj(i -> new TxnView(e.txn(i), "2026-03-01",
                "-1.00", null, null, "EXPENSE", "CHECKING-1")).toList();
        e.result(ToolName.LIST_TRANSACTIONS, "{\"limit\": 24}", new TransactionsView(e.cell("all"), "2026-03",
                "2026-03", new FlowView("-24.00", "0.00", "-24.00", 24), txns, false));

        List<String> lines = FallbackAnswer.render(e.build()).lines().toList();

        assertThat(lines).hasSize(1 + FallbackAnswer.MAX_LINES + 1);
        assertThat(lines.get(1)).isEqualTo("- Transactions · March 2026 · money out 24.00 · money in 0.00 · "
                + "24 transactions [c1]");
        assertThat(lines.get(2)).isEqualTo("- 2026-03-01 · (no merchant) · -1.00 · CHECKING-1 [t1]");
        assertThat(lines.getLast()).isEqualTo("- (5 more rows not shown)");
    }
}
