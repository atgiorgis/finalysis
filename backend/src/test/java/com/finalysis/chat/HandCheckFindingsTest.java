package com.finalysis.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.AnalyticsFixture;
import com.finalysis.chat.citation.Citation;
import com.finalysis.chat.citation.CitationResolver;
import com.finalysis.chat.citation.CitationResolver.CitedAnswer;
import com.finalysis.chat.grounding.AnswerCheck;
import com.finalysis.chat.grounding.AnswerGrounding;
import com.finalysis.chat.grounding.FallbackAnswer;
import com.finalysis.chat.grounding.TurnEvidence;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.CategoryNamesQuery;
import com.finalysis.chat.tool.FigureBasis;
import com.finalysis.chat.tool.ToolProblem;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The findings of the owner's hand check of 2026-12-07 (docs/plans/phase-10.md §17, parts A to C), each on the
 * analytics fixture with real tool results: the fixture is small enough to say what every figure must be. Its
 * merchants are FIXTURE DINER (first seen 2025-12-18, last 2026-04-08), STREAMCO and FIXTURE GROCER, and its data
 * runs from December 2025 to April 2026. The same findings on ten years are in {@code Edition2WindowTest}. Answers
 * are written by the test; no model.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HandCheckFindingsTest {

    private static final String DINER = "FIXTURE DINER";

    private final ImportTestSupport support;
    private final AnalyticsFixture fixture;
    private final JsonMapper json;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final AnswerGrounding grounding;
    private final CitationResolver citations;

    HandCheckFindingsTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                          ToolExecutor executor, OutboundTurnFactory turns, AnswerGrounding grounding,
                          CitationResolver citations) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.fixture = new AnalyticsFixture(support, jdbc, json);
        this.json = json;
        this.executor = executor;
        this.turns = turns;
        this.grounding = grounding;
        this.citations = citations;
    }

    @BeforeAll
    void importFixture() throws Exception {
        fixture.load();
    }

    @AfterAll
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    /** One turn: its tool calls as they are made, and the evidence an answer is checked against. */
    private final class Turn {

        final OutboundTurn turn = turns.start();
        final List<TurnEvidence.Result> results = new ArrayList<>();

        ToolOutcome call(String tool, String arguments) {
            ToolCall call = new ToolCall(tool, arguments);
            ToolOutcome outcome = executor.execute(call, turn);
            results.add(new TurnEvidence.Result(call, outcome));
            return outcome;
        }

        JsonNode result(String tool, String arguments) {
            ToolOutcome outcome = call(tool, arguments);
            assertThat(outcome.status()).as(tool + " " + arguments + " " + outcome.json()).isEqualTo(ToolStatus.OK);
            return json.readTree(outcome.json()).get("result");
        }

        TurnEvidence evidence() {
            return new TurnEvidence("", results, turn.refs(), CategoryNamesQuery.sorted(turn.categories()));
        }

        CitedAnswer cite(String answer) {
            AnswerCheck check = grounding.check(answer, evidence());
            assertThat(check.ungrounded()).as(answer).isEmpty();
            return citations.cite(check, turn.refs());
        }
    }

    private static List<JsonNode> list(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private static BigDecimal money(JsonNode node) {
        return new BigDecimal(node.asString());
    }

    // ------------------------------------------------------------------ A: citations

    /** A2: "All spending and income · 2019" and "· 2019–2019" were listed as two sources. */
    @Test
    void aOneYearRangeListsItsYearAndItsTotalAsOneSource() {
        Turn t = new Turn();
        JsonNode result = t.result("get_yearly_totals", "{\"fromYear\": 2026, \"toYear\": 2026}");
        String year = result.get("years").get(0).get("ref").asString();
        String total = result.get("total").get("ref").asString();
        String spent = result.get("total").get("spent").asString();
        assertThat(year).as("the model reads two refs: the year's row and the range's total").isNotEqualTo(total);

        CitedAnswer cited = t.cite("In 2026 you spent $" + spent + " [" + year + "]. Over the whole range that is $"
                + spent + " [" + total + "].");

        assertThat(cited.citations()).as("both are the same rows: one source").singleElement().satisfies(c -> {
            Citation.Total source = (Citation.Total) c;
            assertThat(source.marker()).isEqualTo(1);
            assertThat(source.label()).isEqualTo("All spending and income · 2026");
            assertThat(source.figures()).extracting(Citation.CitedFigure::field).containsOnlyOnce("spent");
        });
        assertThat(cited.text()).isEqualTo("In 2026 you spent $" + spent + " [1]. Over the whole range that is $"
                + spent + " [1].");
    }

    /** A3: a fourth row under an answer with three markers. */
    @Test
    void aSourceTheAnswerNeverMarksIsNotListed() {
        Turn t = new Turn();
        List<JsonNode> months = list(t.result("get_month_totals", "{\"from\": \"2026-03\", \"to\": \"2026-04\"}")
                .get("months"));
        JsonNode march = months.get(0);
        JsonNode april = months.get(1);

        CitedAnswer cited = t.cite("In March you received $" + march.get("income").asString() + " ["
                + march.get("ref").asString() + "]. In April you spent $"
                + money(april.get("spending")).abs().toPlainString() + ".");

        assertThat(cited.citations()).as("April's figure is grounded, and its row is not marked").singleElement()
                .satisfies(c -> assertThat(((Citation.Total) c).label()).startsWith("Totals · 2026-03"));
        assertThat(cited.text()).endsWith("[1]. In April you spent $"
                + money(april.get("spending")).abs().toPlainString() + ".");
    }

    /** A3, what is kept: without any marker, the figures still have their sources behind them. */
    @Test
    void anAnswerWithoutAnyMarkerStillListsTheSourcesOfItsFigures() {
        Turn t = new Turn();
        JsonNode april = t.result("get_month_totals", "{\"month\": \"2026-04\"}").get("months").get(0);

        CitedAnswer cited = t.cite("In April you spent $" + money(april.get("spending")).abs().toPlainString() + ".");

        assertThat(cited.citations()).singleElement()
                .satisfies(c -> assertThat(((Citation.Total) c).label()).startsWith("Totals · 2026-04"));
    }

    /** A4: "your first mortgage payment was on June 1, 2019 [1]", where [1] opened the merchant's 24 months. */
    @Test
    void aFirstSeenDateMarkedThroughItsRowCitesTheTransactionOfThatDate() {
        Turn t = new Turn();
        JsonNode diner = t.result("get_merchant_totals", "{\"merchants\": [\"" + DINER + "\"]}").get("merchants")
                .get(0);
        assertThat(diner.get("firstSeen").asString()).isEqualTo("2025-12-18");
        String row = diner.get("ref").asString();

        for (String written : List.of("December 18, 2025", "Dec 18th, 2025", "18 December 2025", "2025-12-18",
                "12/18/2025")) {
            CitedAnswer cited = t.cite("Your first payment to the diner was on " + written + " [" + row + "].");

            assertThat(cited.citations()).as(written).singleElement().satisfies(c -> {
                assertThat(c).isInstanceOf(Citation.Txn.class);
                assertThat(((Citation.Txn) c).txn().txnDate()).hasToString("2025-12-18");
                assertThat(((Citation.Txn) c).txn().merchant()).isEqualTo(DINER);
            });
            assertThat(cited.text()).isEqualTo("Your first payment to the diner was on " + written + " [1].");
        }

        // the last seen date the same way, from a search candidate's row
        JsonNode candidate = list(t.result("search_transactions", "{\"query\": \"diner\", \"limit\": 5}")
                .get("candidates")).stream().filter(c -> DINER.equals(c.get("merchant").asString())).findFirst()
                .orElseThrow();
        CitedAnswer last = t.cite("The latest one was on April 8, 2026 [" + candidate.get("ref").asString() + "].");
        assertThat(last.citations()).singleElement()
                .satisfies(c -> assertThat(((Citation.Txn) c).txn().txnDate()).hasToString("2026-04-08"));
    }

    /** A4: the row stays cited when the sentence also quotes its figure; a date that is not the row's changes nothing. */
    @Test
    void aDateClaimKeepsItsRowOnlyWhenTheSentenceAlsoQuotesTheRowsFigure() {
        Turn t = new Turn();
        JsonNode diner = t.result("get_merchant_totals", "{\"merchants\": [\"" + DINER + "\"]}").get("merchants")
                .get(0);
        String row = diner.get("ref").asString();
        String spent = diner.get("spent").asString();

        CitedAnswer both = t.cite("You have spent $" + spent + " at the diner since December 18, 2025 [" + row + "].");
        assertThat(both.citations()).extracting(Citation::kind)
                .containsExactly(Citation.Kind.TRANSACTION, Citation.Kind.TOTAL);
        assertThat(both.text()).endsWith("since December 18, 2025 [1, 2].");

        CitedAnswer other = t.cite("You spent $" + spent + " at the diner; today is December 19, 2025 [" + row + "].");
        assertThat(other.citations()).extracting(Citation::kind).containsExactly(Citation.Kind.TOTAL);

        CitedAnswer apart = t.cite("It started on December 18, 2025. You spent $" + spent + " there [" + row + "].");
        assertThat(apart.citations()).as("the date is in another sentence than the marker")
                .extracting(Citation::kind).containsExactly(Citation.Kind.TOTAL);
    }

    // ------------------------------------------------------------------ B: the raw-figures card

    /** B1: twelve lines of "spent 0.00 · received 0.00 · net 0.00 · 0 transactions", each with a link. */
    @Test
    void theRawFiguresCardFoldsTheYearsWithoutTransactionsIntoOneLine() {
        Turn t = new Turn();
        JsonNode result = t.result("get_yearly_totals", "{\"account\": \"CARD-1\", \"fromYear\": 2020, "
                + "\"toYear\": 2026}");
        List<Integer> withRows = list(result.get("years")).stream().filter(y -> y.get("count").asInt() > 0)
                .map(y -> y.get("year").asInt()).toList();
        assertThat(withRows).as("the card's data is December 2025 to April 2026").containsExactly(2025, 2026);

        String card = FallbackAnswer.render(t.evidence());

        List<String> lines = card.lines().skip(1).toList();
        assertThat(lines).as(card).hasSize(4);
        assertThat(lines.get(0)).startsWith("- 2025 · CARD-1 · spent ");
        assertThat(lines.get(1)).startsWith("- 2026 · CARD-1 · spent ");
        assertThat(lines.get(2)).isEqualTo("- CARD-1 · no transactions 2020 to 2024");
        assertThat(lines.get(3)).startsWith("- 2020 to 2026 in total · CARD-1 · spent ");
        assertThat(card).doesNotContainPattern("· 0 transactions");
        // still grounded, and only the rows with transactions are cited
        assertThat(grounding.check(card, t.evidence()).ungrounded()).isEmpty();
        assertThat(citations.citeFallback(card, t.turn.refs()).citations()).hasSize(3);
    }

    /** B1, as it was seen: a merchant with nothing in any year of the range is one line. */
    @Test
    void aMerchantWithNothingInTheRangeIsOneLineOfTheCard() {
        Turn t = new Turn();
        t.result("get_yearly_totals", "{\"merchants\": [\"STREAMCO\"], \"fromYear\": 2020, \"toYear\": 2023}");
        t.result("get_yearly_totals", "{\"merchants\": [\"" + DINER + "\"], \"fromYear\": 2024, \"toYear\": 2024}");

        String card = FallbackAnswer.render(t.evidence());

        assertThat(card.lines().skip(1)).containsExactly("- STREAMCO · no transactions 2020 to 2023",
                "- " + DINER + " · no transactions in 2024");
        assertThat(grounding.check(card, t.evidence()).ungrounded()).isEmpty();
        assertThat(citations.citeFallback(card, t.turn.refs()).citations()).isEmpty();
    }

    /** B2 (d-y07): the series' line had the typical and the last amount, not the first. */
    @Test
    void theRawFiguresCardPrintsARecurringSeriesFirstAmount() {
        Turn t = new Turn();
        JsonNode streamco = list(t.result("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}")
                .get("items")).stream().filter(s -> "STREAMCO".equals(s.get("merchant").asString())).findFirst()
                .orElseThrow();
        assertThat(streamco.get("firstAmount").asString()).isEqualTo("9.99");
        assertThat(streamco.get("lastAmount").asString()).isEqualTo("11.49");

        String line = FallbackAnswer.render(t.evidence()).lines().filter(l -> l.contains("STREAMCO")).findFirst()
                .orElseThrow();

        assertThat(line).contains("· first 9.99 · typical ").contains("· last 11.49 · ");
        assertThat(grounding.check(FallbackAnswer.render(t.evidence()), t.evidence()).ungrounded()).isEmpty();
    }

    // ------------------------------------------------------------------ C: tools

    /** C1: several merchants over several years needed a call each and had no row that was the answer. */
    @Test
    void yearlyTotalsTakeSeveralMerchantsAndReturnThemTogether() {
        List<String> names = List.of(DINER, "STREAMCO", "FIXTURE GROCER");
        Turn t = new Turn();
        JsonNode together = t.result("get_yearly_totals", "{\"merchants\": [\"" + String.join("\", \"", names)
                + "\"]}");

        assertThat(together.get("merchant").isNull()).isTrue();
        assertThat(list(together.get("years"))).extracting(y -> y.get("year").asInt()).containsExactly(2025, 2026);
        assertThat(list(together.get("merchants"))).extracting(m -> m.get("merchant").asString())
                .containsExactlyElementsOf(names);

        // each merchant alone, by its own call: the same figures as its row, and the rows add up to "together"
        for (String field : List.of("spent", "received", "net", "count")) {
            BigDecimal sum = BigDecimal.ZERO;
            BigDecimal sum2026 = BigDecimal.ZERO;
            for (int i = 0; i < names.size(); i++) {
                JsonNode alone = new Turn().result("get_yearly_totals", "{\"merchants\": [\"" + names.get(i)
                        + "\"]}");
                assertThat(alone.get("merchant").asString()).isEqualTo(names.get(i));
                assertThat(alone.has("merchants")).as("one merchant's result is what it was").isFalse();
                assertThat(together.get("merchants").get(i).get(field).asString()).as(names.get(i) + " " + field)
                        .isEqualTo(alone.get("total").get(field).asString());
                sum = sum.add(money(alone.get("total").get(field)));
                sum2026 = sum2026.add(money(alone.get("years").get(1).get(field)));
            }
            assertThat(money(together.get("total").get(field))).as("total " + field).isEqualByComparingTo(sum);
            assertThat(money(together.get("years").get(1).get(field))).as("2026 " + field)
                    .isEqualByComparingTo(sum2026);
        }
        // every figure is the sum its citation claims, over one drill-down per merchant
        List<JsonNode> cells = new ArrayList<>(list(together.get("years")));
        cells.add(together.get("total"));
        cells.addAll(list(together.get("merchants")));
        CitedAnswer cited = citations.citeFallback(cells.stream().map(c -> "[" + c.get("ref").asString() + "]")
                .reduce("", String::concat), t.turn.refs());
        assertThat(cited.citations()).hasSize(cells.size());
        for (JsonNode cell : cells) {
            var target = (com.finalysis.chat.tool.RefRegistry.Cell) t.turn.refs().target(cell.get("ref").asString())
                    .orElseThrow();
            Citation.Total source = (Citation.Total) cited.citations().stream()
                    .filter(c -> ((Citation.Total) c).label().equals(target.label())).findFirst().orElseThrow();
            for (String field : List.of("spent", "received", "net", "count")) {
                FigureBasis basis = target.figures().get(field);
                BigDecimal sum = BigDecimal.ZERO;
                for (FigureBasis.Term term : basis.terms()) {
                    Citation.DrillDown rows = java.util.stream.Stream.concat(source.drillDowns().stream(),
                                    source.figures().stream().flatMap(f -> f.terms().stream())
                                            .map(Citation.Term::drillDown))
                            .filter(d -> d.params().equals(term.drillDown())).findFirst().orElseThrow();
                    BigDecimal part = basis.component() == FigureBasis.Component.COUNT
                            ? BigDecimal.valueOf(rows.count()) : rows.total().net();
                    sum = sum.add(part.multiply(BigDecimal.valueOf(term.sign())));
                }
                assertThat(sum).as(target.label() + " " + field).isEqualByComparingTo(money(cell.get(field)));
            }
        }
    }

    /** C2 (d-y07): the merchant filter refused "Netflix" because the stored name is NETFLIX.COM. */
    @Test
    void aMerchantArgumentThatCanOnlyMeanOneMerchantIsThatMerchant() {
        Turn t = new Turn();

        JsonNode series = t.result("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 5, "
                + "\"merchant\": \"Streamco\"}");
        assertThat(list(series.get("items"))).isNotEmpty()
                .allSatisfy(s -> assertThat(s.get("merchant").asString()).isEqualTo("STREAMCO"));

        JsonNode listed = t.result("list_transactions", "{\"merchant\": \"diner\", \"limit\": 5}");
        assertThat(list(listed.get("items"))).isNotEmpty()
                .allSatisfy(x -> assertThat(x.get("merchant").asString()).isEqualTo(DINER));

        JsonNode totals = t.result("get_merchant_totals", "{\"merchants\": [\"Diner\", \"grocer\"]}");
        assertThat(list(totals.get("merchants"))).extracting(m -> m.get("merchant").asString())
                .containsExactly(DINER, "FIXTURE GROCER");

        // a name exactly as results show it is itself, as before
        assertThat(t.result("list_transactions", "{\"merchant\": \"" + DINER + "\", \"limit\": 5}").get("total")
                .get("count").asInt()).isEqualTo(listed.get("total").get("count").asInt());
    }

    /** C2: a name that could be several, or none, is an error the model can correct from the names it lists. */
    @Test
    void aMerchantArgumentThatCouldBeSeveralIsAnErrorNamingTheClosest() {
        Turn t = new Turn();

        ToolOutcome several = t.call("list_transactions", "{\"merchant\": \"Fixture\", \"limit\": 5}");
        assertThat(several.status()).isEqualTo(ToolStatus.INVALID_ARGUMENTS);
        JsonNode field = json.readTree(several.json()).get("fields").get(0);
        assertThat(field.get("name").asString()).isEqualTo("merchant");
        assertThat(field.get("message").asString()).isEqualTo(ToolProblem.valueOf("NOT_A_MERCHANT_CLOSEST").text());
        assertThat(list(field.get("merchants"))).extracting(JsonNode::asString)
                .as("the first five of the fixture's many FIXTURE names, in name order").hasSize(5).contains(DINER)
                .isSorted().allSatisfy(name -> assertThat(name).startsWith("FIXTURE "));

        ToolOutcome some = t.call("get_yearly_totals", "{\"merchants\": [\"Corner Diner Zzyzx\"]}");
        assertThat(some.status()).isEqualTo(ToolStatus.INVALID_ARGUMENTS);
        JsonNode close = json.readTree(some.json()).get("fields").get(0);
        assertThat(close.get("name").asString()).isEqualTo("merchants");
        assertThat(list(close.get("merchants"))).extracting(JsonNode::asString).containsExactly(DINER);
        assertThat(some.json()).as("what the model sent is never echoed").doesNotContain("Zzyzx")
                .doesNotContain("Corner");

        ToolOutcome none = t.call("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 5, "
                + "\"merchant\": \"Zzyzx\"}");
        assertThat(none.status()).isEqualTo(ToolStatus.INVALID_ARGUMENTS);
        JsonNode nothing = json.readTree(none.json()).get("fields").get(0);
        assertThat(nothing.get("message").asString()).isEqualTo(ToolProblem.NOT_A_MERCHANT.text());
        assertThat(nothing.has("merchants")).isFalse();
    }
}
