package com.finalysis.chat;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.chat.citation.Citation;
import com.finalysis.chat.citation.CitationResolver;
import com.finalysis.chat.grounding.AnswerCheck;
import com.finalysis.chat.grounding.AnswerGrounding;
import com.finalysis.chat.grounding.FallbackAnswer;
import com.finalysis.chat.grounding.TurnEvidence;
import com.finalysis.chat.outbound.ChatPayloadGuard;
import com.finalysis.chat.outbound.ContextBlockFactory;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.CategoryNamesQuery;
import com.finalysis.chat.tool.ToolRegistry;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * Step 10-10, "seeing past 24 months" (docs/plans/phase-10.md §15), on the ten years of edition 2, read from the tool
 * results the model reads. Each test is one thing the first edition 2 runs got wrong for want of it (§14): the data's
 * start taken for a default range's start (a, b), a total or a best year longer than 24 months (c), when a merchant
 * started or ended (d), a series that ended years ago and one on a closed account (e). The expected dates and figures
 * are the generator's, the same the MULTI_YEAR questions expect. No model.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Tag(BuildLevels.SLOW)
class Edition2WindowTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 15);
    private static final String MORTGAGE = "CEDAR RIDGE MORTGAGE PMT";
    private static final String CAR_LOAN = "LAKESHORE AUTO FINANCE LOAN PMT";
    private static final String PAYROLL = "BRIGHTWAY LOGISTICS PAYROLL";

    private final MockMvc mockMvc;
    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final ContextBlockFactory context;
    private final CitationResolver citations;
    private final AnswerGrounding grounding;
    private final ChatPrompt prompt;
    private final ChatPayloadGuard guard;
    private final ToolRegistry registry;
    private final ChatProperties limits;

    Edition2WindowTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                       ToolExecutor executor, OutboundTurnFactory turns, ContextBlockFactory context,
                       CitationResolver citations, AnswerGrounding grounding, ChatPrompt prompt,
                       ChatPayloadGuard guard, ToolRegistry registry, ChatProperties limits) {
        this.grounding = grounding;
        this.prompt = prompt;
        this.guard = guard;
        this.registry = registry;
        this.limits = limits;
        this.mockMvc = mockMvc;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, json);
        this.jdbc = jdbc;
        this.json = json;
        this.executor = executor;
        this.turns = turns;
        this.context = context;
        this.citations = citations;
    }

    @BeforeAll
    void importEdition2() throws Exception {
        sample.applyAnswerKey(jdbc, sample.load());
        for (String merchant : List.of(MORTGAGE, CAR_LOAN, PAYROLL, "NETFLIX.COM")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM txn WHERE merchant = ?", Integer.class, merchant))
                    .as("the stored merchant %s", merchant).isPositive();
        }
    }

    @AfterAll
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    private ToolOutcome call(OutboundTurn turn, String tool, String arguments) {
        return executor.execute(new ToolCall(tool, arguments), turn);
    }

    /** One tool call's whole result, as the model receives it; a result cut to its size cap fails the test. */
    private JsonNode result(OutboundTurn turn, String tool, String arguments) {
        ToolOutcome outcome = call(turn, tool, arguments);
        assertThat(outcome.status()).as(tool + " " + arguments).isEqualTo(ToolStatus.OK);
        assertThat(outcome.shortened()).as("%s %s: the whole result was read", tool, arguments).isFalse();
        return json.readTree(outcome.json()).get("result");
    }

    private JsonNode result(String tool, String arguments) {
        return result(turns.start(), tool, arguments);
    }

    private static List<JsonNode> list(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static BigDecimal money(JsonNode node) {
        return new BigDecimal(node.asString());
    }

    private static JsonNode named(JsonNode rows, String field, String value) {
        return list(rows).stream().filter(r -> value.equals(text(r.get(field)))).findFirst()
                .orElseThrow(() -> new AssertionError("no row with " + field + " " + value + " in " + rows));
    }

    // ------------------------------------------------------------------ a: where the data starts

    @Test
    void theContextBlockSaysWhereTheDataStarts() {
        JsonNode block = json.valueToTree(context.build(turns.start(), TODAY));

        assertThat(text(block.get("firstMonth"))).as("the first card statement starts on 2016-09-15").isEqualTo("2016-09");
        assertThat(text(block.get("latestMonth"))).isEqualTo("2026-10");
        assertThat(text(block.get("latestCompleteMonth"))).isEqualTo("2026-09");
    }

    // ------------------------------------------------------------------ b: a clamped default says so

    @Test
    void aDefaultRangeCutToTheWindowSaysTheDataStartsEarlierAndAGivenRangeSaysNothing() {
        OutboundTurn turn = turns.start();
        Map<String, String> byDefault = Map.of(
                "search_transactions", "{\"query\": \"mortgage\", \"limit\": 5}",
                "get_merchant_totals", "{\"merchants\": [\"" + MORTGAGE + "\"]}",
                "get_alerts", "{\"limit\": 5}",
                "get_top_merchants", "{\"limit\": 5}",
                "list_transactions", "{\"limit\": 5}");
        byDefault.forEach((tool, arguments) -> {
            JsonNode cut = result(turn, tool, arguments);
            assertThat(text(cut.get("from"))).as(tool + ": 24 months ending at the latest").isEqualTo("2024-11");
            assertThat(text(cut.get("to"))).as(tool).isEqualTo("2026-10");
            assertThat(text(cut.get("earlierDataFrom"))).as(tool + ": the data starts before from").isEqualTo("2016-09");
        });
        Map<String, String> given = Map.of(
                "search_transactions", "{\"query\": \"mortgage\", \"from\": \"2019-01\", \"to\": \"2019-12\", \"limit\": 5}",
                "get_merchant_totals", "{\"merchants\": [\"" + MORTGAGE + "\"], \"month\": \"2019-06\"}",
                "get_alerts", "{\"from\": \"2025-01\", \"to\": \"2025-06\", \"limit\": 5}",
                "get_top_merchants", "{\"month\": \"2020-03\", \"limit\": 5}",
                "list_transactions", "{\"from\": \"2017-01\", \"to\": \"2017-02\", \"limit\": 5}");
        given.forEach((tool, arguments) -> assertThat(result(turn, tool, arguments).has("earlierDataFrom"))
                .as(tool + " " + arguments + ": the model chose the range").isFalse());
        // a default that reaches the data's start is not cut either: `to` alone, 21 months after the first
        JsonNode early = result(turn, "list_transactions", "{\"to\": \"2018-05\", \"limit\": 5}");
        assertThat(text(early.get("from"))).isEqualTo("2016-09");
        assertThat(early.has("earlierDataFrom")).isFalse();
    }

    // ------------------------------------------------------------------ c: get_yearly_totals

    @Test
    void tenYearsAreOneRowEachWithATotalTheAppSummed() {
        JsonNode r = result("get_yearly_totals", "{}");

        assertThat(r.get("fromYear").asInt()).isEqualTo(2016);
        assertThat(r.get("toYear").asInt()).isEqualTo(2026);
        List<JsonNode> years = list(r.get("years"));
        assertThat(years).extracting(y -> y.get("year").asInt())
                .containsExactly(2016, 2017, 2018, 2019, 2020, 2021, 2022, 2023, 2024, 2025, 2026);
        assertThat(years).extracting(y -> y.get("monthsWithData").asInt())
                .as("2016 starts in September; 2026 runs into October").containsExactly(4, 12, 12, 12, 12, 12, 12, 12, 12, 12, 10);
        assertThat(list(r.get("partialYears"))).extracting(JsonNode::asInt).containsExactly(2016, 2026);

        for (String figure : List.of("spent", "received", "net")) {
            assertThat(money(r.get("total").get(figure))).as("total " + figure + " is the sum of the years")
                    .isEqualByComparingTo(years.stream().map(y -> money(y.get(figure)))
                            .reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        assertThat(r.get("total").get("count").asInt())
                .isEqualTo(years.stream().mapToInt(y -> y.get("count").asInt()).sum());
        assertThat(years).allSatisfy(y -> assertThat(money(y.get("net")))
                .isEqualByComparingTo(money(y.get("received")).subtract(money(y.get("spent")))));

        // the highest year is Java's pick among the full years
        List<JsonNode> full = years.stream().filter(y -> y.get("monthsWithData").asInt() == 12).toList();
        JsonNode most = full.stream().max((a, b) -> money(a.get("spent")).compareTo(money(b.get("spent")))).orElseThrow();
        assertThat(r.get("highestSpentYear").asInt()).isEqualTo(most.get("year").asInt());
        JsonNode earned = full.stream().max((a, b) -> money(a.get("received")).compareTo(money(b.get("received"))))
                .orElseThrow();
        assertThat(r.get("highestReceivedYear").asInt()).isEqualTo(earned.get("year").asInt());
    }

    /** d-y02's and d-y06's figures, and a year against the tools that already return it. */
    @Test
    void aCategoryByYearIsWhatTheOtherToolsReturnForEachYearAndNamesTheHighest() {
        OutboundTurn turn = turns.start();
        JsonNode dining = result(turn, "get_yearly_totals", "{\"fromYear\": 2020, \"toYear\": 2025, "
                + "\"category\": \"Dining\"}");

        assertThat(text(dining.get("category"))).isEqualTo("Dining");
        assertThat(list(dining.get("years"))).hasSize(6);
        assertThat(list(dining.get("partialYears"))).isEmpty();
        JsonNode y2023 = list(dining.get("years")).stream().filter(y -> y.get("year").asInt() == 2023).findFirst()
                .orElseThrow();
        assertThat(text(y2023.get("spent"))).as("d-y02: dining in 2023").isEqualTo("6463.31");
        assertThat(text(result(turn, "compare_periods", "{\"measure\": \"CATEGORY_SPENT\", \"category\": \"Dining\", "
                + "\"a\": {\"from\": \"2023-01\", \"to\": \"2023-12\"}, \"b\": {\"from\": \"2022-01\", \"to\": "
                + "\"2022-12\"}}").get("a").get("value"))).as("compare_periods for the same year").isEqualTo("6463.31");
        int highest = dining.get("highestSpentYear").asInt();
        JsonNode best = list(dining.get("years")).stream().filter(y -> y.get("year").asInt() == highest).findFirst()
                .orElseThrow();
        assertThat(text(best.get("spent"))).as("d-y06: the highest dining year of 2020 to 2025").isEqualTo("6997.74");
        assertThat(list(dining.get("years"))).allSatisfy(y ->
                assertThat(money(y.get("spent"))).isLessThanOrEqualTo(new BigDecimal("6997.74")));

        JsonNode interest = result(turn, "get_yearly_totals", "{\"fromYear\": 2021, \"toYear\": 2021, "
                + "\"category\": \"Interest\"}");
        assertThat(text(interest.get("years").get(0).get("received"))).as("d-y10: interest in 2021").isEqualTo("60.48");
        assertThat(text(interest.get("total").get("received"))).isEqualTo("60.48");
    }

    /**
     * Dev set version 8's three questions (d-y13 to d-y15): the tool returns the figures the set expects, which
     * {@code ChatQuestionSetsTest} recomputes from the generator's key and not from any chat code.
     */
    @Test
    void theYearlyToolReturnsWhatTheNewQuestionsExpect() {
        OutboundTurn turn = turns.start();
        assertThat(text(result(turn, "get_yearly_totals", "{\"category\": \"Groceries\"}").get("total").get("spent")))
                .as("d-y13: groceries since the data starts").isEqualTo("118172.88");

        JsonNode all = result(turn, "get_yearly_totals", "{}");
        assertThat(all.get("highestSpentYear").asInt()).as("d-y14: the year of the house").isEqualTo(2019);
        assertThat(text(list(all.get("years")).stream().filter(y -> y.get("year").asInt() == 2019).findFirst()
                .orElseThrow().get("spent"))).as("d-y14").isEqualTo("75196.11");

        assertThat(text(result(turn, "get_yearly_totals", "{\"fromYear\": 2017, \"toYear\": 2025}").get("total")
                .get("received"))).as("d-y15: income from 2017 through 2025").isEqualTo("525625.85");
    }

    @Test
    void aMerchantAndAnAccountByYearShowWhenEachWasThere() {
        OutboundTurn turn = turns.start();
        List<JsonNode> mortgage = list(result(turn, "get_yearly_totals", "{\"merchants\": [\"" + MORTGAGE + "\"]}")
                .get("years"));
        assertThat(mortgage.stream().filter(y -> money(y.get("spent")).signum() > 0).map(y -> y.get("year").asInt()))
                .as("the mortgage ran from June 2019 to March 2026").containsExactly(2019, 2020, 2021, 2022, 2023,
                        2024, 2025, 2026);
        JsonNode payroll = result(turn, "get_yearly_totals", "{\"merchants\": [\"" + PAYROLL + "\"]}");
        assertThat(list(payroll.get("years")).stream().filter(y -> money(y.get("received")).signum() > 0)
                .map(y -> y.get("year").asInt()).findFirst()).as("paychecks from Brightway start in 2021").contains(2021);

        JsonNode card = result(turn, "get_yearly_totals", "{\"account\": \"CARD-3\", \"fromYear\": 2023, "
                + "\"toYear\": 2025}");
        assertThat(list(card.get("years"))).extracting(y -> y.get("monthsWithData").asInt())
                .as("the card closed on 2024-06-30").containsExactly(12, 6, 0);
        assertThat(text(card.get("years").get(2).get("spent"))).isEqualTo("0.00");
    }

    @Test
    void theYearlyToolRefusesWhatItCantAnswerWithACorrectableError() {
        OutboundTurn turn = turns.start();
        for (String arguments : List.of("{\"fromYear\": 2000, \"toYear\": 2030}", "{\"fromYear\": 2026, \"toYear\": 2020}",
                "{\"fromYear\": 1999}", "{\"category\": \"Dining\", \"merchants\": [\"" + MORTGAGE + "\"]}",
                "{\"merchants\": [\"NO SUCH MERCHANT ANYWHERE\"]}", "{\"merchants\": []}",
                "{\"merchant\": \"" + MORTGAGE + "\"}", "{\"from\": \"2020-01\"}")) {
            ToolOutcome outcome = call(turn, "get_yearly_totals", arguments);
            assertThat(outcome.status()).as(arguments).isEqualTo(ToolStatus.INVALID_ARGUMENTS);
        }
        assertThat(call(turn, "get_yearly_totals", "{\"fromYear\": 2000, \"toYear\": 2030}").json())
                .contains("the range is at most 30 years, both ends included");
        assertThat(call(turn, "get_yearly_totals", "{\"fromYear\": 2000, \"toYear\": 2029}").status())
                .as("thirty years is one result").isEqualTo(ToolStatus.OK);
    }

    // ------------------------------------------------------------------ d: first and last seen

    @Test
    void whenAMerchantStartedOrEndedIsALookupWithTheStatementLineToCite() {
        OutboundTurn turn = turns.start();
        JsonNode mortgage = named(result(turn, "search_transactions", "{\"query\": \"mortgage\", \"limit\": 5}")
                .get("candidates"), "merchant", MORTGAGE);
        assertThat(text(mortgage.get("firstSeen"))).as("d-y04").isEqualTo("2019-06-01");
        assertThat(text(mortgage.get("lastSeen"))).startsWith("2026-03");

        JsonNode loan = named(result(turn, "get_merchant_totals", "{\"merchants\": [\"" + CAR_LOAN + "\"]}")
                .get("merchants"), "merchant", CAR_LOAN);
        assertThat(text(loan.get("spent"))).as("nothing in the default 24 months").isEqualTo("0.00");
        assertThat(text(loan.get("firstSeen"))).isEqualTo("2017-03-08");
        assertThat(text(loan.get("lastSeen"))).as("d-y05").isEqualTo("2022-02-08");

        JsonNode payroll = named(result(turn, "search_transactions", "{\"query\": \"Brightway Logistics\", "
                + "\"limit\": 5}").get("candidates"), "merchant", PAYROLL);
        assertThat(text(payroll.get("firstSeen"))).as("d-y08, though a paycheck is no spending").isEqualTo("2021-09-10");

        // each date comes with the ref of its transaction, which resolves to the statement line
        String markers = "[" + text(mortgage.get("firstSeenTxn")) + "] [" + text(loan.get("lastSeenTxn")) + "] ["
                + text(payroll.get("firstSeenTxn")) + "]";
        List<Citation> cited = citations.citeFallback("Dates: " + markers, turn.refs()).citations();
        assertThat(cited).hasSize(3).allSatisfy(c -> assertThat(c).isInstanceOf(Citation.Txn.class));
        assertThat(cited).extracting(c -> ((Citation.Txn) c).txn().txnDate().toString())
                .containsExactly("2019-06-01", "2022-02-08", "2021-09-10");
        assertThat(((Citation.Txn) cited.getFirst()).txn().sourceLine().text()).contains("CEDAR RIDGE MORTGAGE");
    }

    // ------------------------------------------------------------------ e: recurring charges

    @Test
    void aSeriesThatEndedYearsAgoIsReachedByItsMerchantWithItsFirstAndLastAmounts() throws Exception {
        OutboundTurn turn = turns.start();
        JsonNode newest = result(turn, "get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}");
        assertThat(newest.get("truncated").asBoolean()).as("more than 25 series in ten years").isTrue();
        assertThat(list(newest.get("items"))).as("the list holds the newest; the loan is not among them")
                .noneMatch(s -> CAR_LOAN.equals(text(s.get("merchant"))));

        List<JsonNode> loan = list(result(turn, "get_recurring_charges", "{\"status\": \"ACTIVE\", \"limit\": 25, "
                + "\"merchant\": \"" + CAR_LOAN + "\"}").get("items"));
        assertThat(loan).as("with merchant, whatever status says").singleElement().satisfies(s -> {
            assertThat(text(s.get("status"))).isEqualTo("ENDED");
            assertThat(text(s.get("firstDate"))).isEqualTo("2017-03-08");
            assertThat(text(s.get("lastDate"))).as("d-y05").isEqualTo("2022-02-08");
            assertThat(s.get("occurrences").asInt()).isEqualTo(60);
        });

        List<JsonNode> netflix = list(result(turn, "get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25, "
                + "\"merchant\": \"NETFLIX.COM\"}").get("items"));
        assertThat(netflix).isNotEmpty();
        JsonNode series = netflix.getFirst();
        assertThat(text(series.get("firstDate"))).startsWith("2016-10");
        assertThat(text(series.get("firstAmount"))).as("d-y07: the price when the data starts").isEqualTo("9.99");
        assertThat(text(series.get("changeFromFirst"))).as("d-y07: how much it went up, computed (step 10-15)")
                .isEqualTo("5.50");
        assertThat(text(series.get("changePercentFromFirst"))).isEqualTo("55.1");
        assertThat(newest.toString()).as("the list of 25 has no such field, and still fits one result")
                .doesNotContain("changeFromFirst");
        assertThat(text(series.get("lastAmount"))).as("d-y07: the price now").isEqualTo("15.49");

        mockMvc.perform(get("/api/analytics/recurring").param("status", "ACTIVE").param("limit", "5")
                        .param("merchant", CAR_LOAN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].status").value("ENDED"))
                .andExpect(jsonPath("$.items[0].firstAmount").exists());
    }

    @Test
    void aSeriesOnAClosedAccountHasEnded() {
        OutboundTurn turn = turns.start();
        List<JsonNode> active = list(result(turn, "get_recurring_charges", "{\"status\": \"ACTIVE\", \"limit\": 25}")
                .get("items"));
        assertThat(active).isNotEmpty().as("no bill of the joint account or the old card is still charging")
                .noneMatch(s -> List.of("CHECKING-2", "CARD-3").contains(text(s.get("account"))));

        List<JsonNode> joint = list(result(turn, "get_recurring_charges", "{\"status\": \"ENDED\", \"limit\": 25, "
                + "\"account\": \"CHECKING-2\"}").get("items"));
        assertThat(joint).as("its bills, last paid in March 2026, within 45 days of its last statement").isNotEmpty()
                .anySatisfy(s -> assertThat(text(s.get("lastDate"))).startsWith("2026-03"))
                .allSatisfy(s -> assertThat(text(s.get("status"))).isEqualTo("ENDED"));
    }

    // ------------------------------------------------------------------ step 10-12a: the owner's check of 2026-12-07

    /** One call's result as evidence for an answer, as the turn loop keeps it. */
    private TurnEvidence evidence(OutboundTurn turn, String tool, String arguments) {
        ToolCall call = new ToolCall(tool, arguments);
        ToolOutcome outcome = executor.execute(call, turn);
        assertThat(outcome.status()).as(tool + " " + arguments).isEqualTo(ToolStatus.OK);
        return new TurnEvidence("", List.of(new TurnEvidence.Result(call, outcome)), turn.refs(), List.of());
    }

    private static JsonNode result(TurnEvidence evidence) {
        return JsonMapper.builder().build().readTree(evidence.results().getFirst().outcome().json()).get("result");
    }

    /**
     * §17.1, A2 and A1, on the year the owner asked about. One year's row and the total of a one-year range were two
     * sources ("All spending and income · 2019" and "· 2019–2019"); they are one. And a category's yearly total rests
     * on three lists (its income, refund and expense rows), which read "its 0 transactions (part 1 of 3) · its 0
     * transactions (part 2 of 3) · its 232 transactions (part 3 of 3)": the citation keeps all three, since the
     * figure is their sum, and the page links only those with transactions ({@code ChatPage.test.tsx}).
     */
    @Test
    void oneYearIsOneSourceAndACategorysYearRestsOnListsThatAreMostlyEmpty() {
        OutboundTurn turn = turns.start();
        JsonNode all = result(turn, "get_yearly_totals", "{\"fromYear\": 2019, \"toYear\": 2019}");
        String year = text(all.get("years").get(0).get("ref"));
        String total = text(all.get("total").get("ref"));
        assertThat(year).isNotEqualTo(total);

        CitationResolver.CitedAnswer cited = citations.citeFallback("2019 [" + year + "], the range [" + total + "]",
                turn.refs());

        assertThat(cited.text()).isEqualTo("2019 [1], the range [1]");
        assertThat(cited.citations()).singleElement()
                .satisfies(c -> assertThat(((Citation.Total) c).label()).isEqualTo("All spending and income · 2019"));

        JsonNode groceries = result(turn, "get_yearly_totals", "{\"fromYear\": 2019, \"toYear\": 2019, "
                + "\"category\": \"Groceries\"}").get("years").get(0);
        Citation.Total source = (Citation.Total) citations.citeFallback("[" + text(groceries.get("ref")) + "]",
                turn.refs()).citations().getFirst();
        List<Integer> counts = source.drillDowns().stream().map(Citation.DrillDown::count).toList();
        System.out.println("Edition 2: Groceries 2019 rests on lists of " + counts + " transactions");
        assertThat(counts).as("income rows, refund rows, expense rows").hasSize(3).contains(0);
        assertThat(counts.stream().mapToInt(Integer::intValue).sum()).isEqualTo(groceries.get("count").asInt());
    }

    /**
     * §17.1, A4: "your first mortgage payment was on June 1, 2019 [1]", where [1] opened the merchant's total over
     * 2024-11 to 2026-10. The model marked the merchant's row; the citation is now the payment of that day.
     */
    @Test
    void theMortgagesFirstPaymentMarkedThroughItsRowOpensThatPayment() {
        OutboundTurn turn = turns.start();
        TurnEvidence evidence = evidence(turn, "search_transactions", "{\"query\": \"mortgage\", \"limit\": 5}");
        JsonNode mortgage = named(result(evidence).get("candidates"), "merchant", MORTGAGE);
        assertThat(text(mortgage.get("firstSeen"))).isEqualTo("2019-06-01");
        RefRegistryCell row = new RefRegistryCell(turn, text(mortgage.get("ref")));
        assertThat(row.from()).as("the row's own months are the last 24, not 2019").startsWith("2024-");

        AnswerCheck check = grounding.check("Your first mortgage payment was on June 1, 2019 ["
                + text(mortgage.get("ref")) + "].", evidence);
        CitationResolver.CitedAnswer cited = citations.cite(check, turn.refs());

        assertThat(check.grounded()).isTrue();
        assertThat(cited.text()).isEqualTo("Your first mortgage payment was on June 1, 2019 [1].");
        assertThat(cited.citations()).singleElement().satisfies(c -> {
            Citation.CitedTxn txn = ((Citation.Txn) c).txn();
            assertThat(txn.txnDate()).hasToString("2019-06-01");
            assertThat(txn.sourceLine().text()).contains("CEDAR RIDGE MORTGAGE");
        });
    }

    /** The months a cell's first drill-down names. */
    private record RefRegistryCell(OutboundTurn turn, String ref) {

        String from() {
            return ((com.finalysis.chat.tool.RefRegistry.Cell) turn.refs().target(ref).orElseThrow()).drillDowns()
                    .getFirst().get("from");
        }
    }

    /**
     * §17.3, C1: "How much did I spend on rideshares in the last 5 years?" took one call per merchant, had no row that
     * was the answer, and ended on the per-turn token limit. One call now returns a row a year for all of them
     * together, summed in SQL, and each merchant's own total.
     */
    @Test
    void severalMerchantsOverFiveYearsAreOneCallWithARowAYearForAllOfThem() {
        OutboundTurn turn = turns.start();
        List<String> names = jdbc.queryForList("SELECT DISTINCT merchant FROM txn WHERE merchant ~ '(UBER|LYFT)' "
                + "ORDER BY merchant", String.class).stream().map(turn::merchant).distinct().limit(10).toList();
        assertThat(names).as("edition 2's ride merchants").hasSizeGreaterThanOrEqualTo(2);
        String range = ", \"fromYear\": 2022, \"toYear\": 2026}";

        ToolOutcome one = call(turn, "get_yearly_totals", "{\"merchants\": [\"" + String.join("\", \"", names)
                + "\"]" + range);
        assertThat(one.status()).as(one.json()).isEqualTo(ToolStatus.OK);
        assertThat(one.shortened()).isFalse();
        JsonNode together = json.readTree(one.json()).get("result");
        assertThat(list(together.get("years"))).extracting(y -> y.get("year").asInt())
                .containsExactly(2022, 2023, 2024, 2025, 2026);
        assertThat(list(together.get("merchants"))).extracting(m -> text(m.get("merchant")))
                .containsExactlyElementsOf(names);

        int before = 0;
        for (String field : List.of("spent", "count")) {
            BigDecimal total = BigDecimal.ZERO;
            BigDecimal[] years = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
            for (int i = 0; i < names.size(); i++) {
                ToolOutcome alone = call(turns.start(), "get_yearly_totals", "{\"merchants\": [\"" + names.get(i)
                        + "\"]" + range);
                before += field.equals("spent") ? alone.json().length() : 0;
                JsonNode result = json.readTree(alone.json()).get("result");
                assertThat(text(together.get("merchants").get(i).get(field)))
                        .isEqualTo(text(result.get("total").get(field)));
                total = total.add(money(result.get("total").get(field)));
                for (int y = 0; y < years.length; y++) {
                    years[y] = years[y].add(money(result.get("years").get(y).get(field)));
                }
            }
            assertThat(money(together.get("total").get(field))).as(field).isEqualByComparingTo(total);
            for (int y = 0; y < years.length; y++) {
                assertThat(money(together.get("years").get(y).get(field))).as(field + " in year " + y)
                        .isEqualByComparingTo(years[y]);
            }
        }
        assertThat(money(together.get("total").get("spent"))).isPositive();
        System.out.println("Edition 2: " + names.size() + " ride merchants over five years: one result of "
                + one.json().length() + " characters, where a call each was " + before + " in " + names.size()
                + " results");
        assertThat(one.json().length()).isLessThan(before);
    }

    /**
     * §17.3, C2 (d-y07): the recurring filter refused "Netflix", since the stored name is NETFLIX.COM, and the answer
     * took three calls. The name a user says is now the merchant, in one call, with both prices.
     */
    @Test
    void netflixIsReachedByTheNameAUserSays() {
        OutboundTurn turn = turns.start();
        List<JsonNode> netflix = list(result(turn, "get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25, "
                + "\"merchant\": \"Netflix\"}").get("items"));
        assertThat(netflix).isNotEmpty()
                .allSatisfy(s -> assertThat(text(s.get("merchant"))).isEqualTo("NETFLIX.COM"));
        assertThat(text(netflix.getFirst().get("firstAmount"))).isEqualTo("9.99");
        assertThat(text(netflix.getFirst().get("lastAmount"))).isEqualTo("15.49");

        assertThat(text(result(turn, "get_yearly_totals", "{\"merchants\": [\"netflix\"]}").get("merchant")))
                .isEqualTo("NETFLIX.COM");
        assertThat(text(named(result(turn, "get_merchant_totals", "{\"merchants\": [\"Cedar Ridge Mortgage\"]}")
                .get("merchants"), "merchant", MORTGAGE).get("firstSeen"))).isEqualTo("2019-06-01");
    }

    /**
     * §17.2, B1 and B2: the raw-figures card printed a line of zeros, with its links, for every year a merchant had
     * nothing, and left a series' first amount out.
     */
    @Test
    void theRawFiguresCardOnTenYearsFoldsTheEmptyYearsAndShowsASeriesFirstAmount() {
        OutboundTurn turn = turns.start();
        TurnEvidence loan = evidence(turn, "get_yearly_totals", "{\"merchants\": [\"" + CAR_LOAN + "\"], "
                + "\"fromYear\": 2021, \"toYear\": 2026}");

        String card = FallbackAnswer.render(loan);

        assertThat(card.lines().skip(1).toList()).as(card).hasSize(4).satisfies(lines -> {
            assertThat(lines.get(0)).startsWith("- 2021 · " + CAR_LOAN + " · spent ");
            assertThat(lines.get(1)).startsWith("- 2022 · " + CAR_LOAN + " · spent ");
            assertThat(lines.get(2)).isEqualTo("- " + CAR_LOAN + " · no transactions 2023 to 2026");
            assertThat(lines.get(3)).startsWith("- 2021 to 2026 in total · ");
        });
        assertThat(grounding.check(card, loan).ungrounded()).isEmpty();

        String series = FallbackAnswer.render(evidence(turn, "get_recurring_charges", "{\"status\": \"ALL\", "
                + "\"limit\": 25, \"merchant\": \"Netflix\"}"));
        assertThat(series).as("d-y07's two prices, on the card").contains("· first 9.99 · typical ")
                .contains("· last 15.49 · ");
    }

    // ------------------------------------------------------------------ step 10-12b: figures that answer something else

    /**
     * §17.4, D1: "In 2019, your total spending was $75,196.11 across 921 transactions", where the links showed 856
     * spending and 65 income transactions. The year's row had one count, for both measures together, so the only
     * count beside {@code spent} was the wrong one. Each measure now has its own.
     */
    @Test
    void aYearsSpendingHasItsOwnCountBesideIt() {
        OutboundTurn turn = turns.start();
        JsonNode result = result(turn, "get_yearly_totals", "{\"fromYear\": 2019, \"toYear\": 2019}");
        JsonNode year = result.get("years").get(0);
        assertThat(text(year.get("spent"))).isEqualTo("75196.11");
        assertThat(year.get("count").asInt()).as("both measures together, as before").isEqualTo(921);

        assertThat(year.get("spentCount").asInt()).isEqualTo(856);
        assertThat(year.get("receivedCount").asInt()).isEqualTo(65);
        assertThat(result.get("total").get("spentCount").asInt()).isEqualTo(856);
        assertThat(List.copyOf(year.propertyNames())).as("each count right after its amount")
                .containsSubsequence("spent", "spentCount", "received", "receivedCount", "net", "count");

        // each count is the number of rows its amount's own drill-downs list
        com.finalysis.chat.tool.RefRegistry.Cell cell = (com.finalysis.chat.tool.RefRegistry.Cell) turn.refs()
                .target(text(year.get("ref"))).orElseThrow();
        Citation.Total source = (Citation.Total) citations.citeFallback("[" + text(year.get("ref")) + "]",
                turn.refs()).citations().getFirst();
        for (String field : List.of("spentCount", "receivedCount")) {
            int rows = cell.figures().get(field).terms().stream().mapToInt(term -> source.drillDowns().stream()
                    .filter(d -> d.params().equals(term.drillDown())).findFirst().orElseThrow().count()).sum();
            assertThat(rows).as(field).isEqualTo(year.get(field).asInt());
        }

        String card = FallbackAnswer.render(new TurnEvidence("", List.of(new TurnEvidence.Result(
                new ToolCall("get_yearly_totals", "{}"), call(turns.start(), "get_yearly_totals",
                "{\"fromYear\": 2019, \"toYear\": 2019}"))), turn.refs(), List.of()));
        assertThat(card).contains("spent 75,196.11 in 856 transactions").contains(" in 65 transactions")
                .doesNotContain("921");
    }

    /**
     * §17.4, D2: with 503 transactions awaiting review, ten years of groceries came to $116,516.49 across 1,869
     * transactions, where the categorized data has 1,925. First the cause, confirmed: the categorization run on
     * edition 2 left eleven merchants for review, and one of them is a grocer, SALTMARSH SEAFOOD CO, with 56
     * transactions ({@code docs/eval/edition2-categorization-cfa07d109d7e-20261204T154046Z.md}); 1,925 less 56 is
     * 1,869. So the test takes the category off exactly those, as that run left them, and reads the owner's figures.
     * Then the fix: the result says how many transactions of its months have no category.
     */
    @Test
    void uncategorizedTransactionsExplainTheGroceriesGapAndTheResultNowSaysSo() {
        String groceries = "{\"category\": \"Groceries\"}";
        ToolOutcome categorized = call(turns.start(), "get_yearly_totals", groceries);
        JsonNode all = json.readTree(categorized.json());
        assertThat(all.get("result").get("total").get("spentCount").asInt()).as("the eval's count").isEqualTo(1925);
        assertThat(text(all.get("result").get("total").get("spent"))).as("d-y13").isEqualTo("118172.88");
        assertThat(all.has("dataNotes")).as("everything has a category: nothing to note").isFalse();

        String merchant = "SALTMARSH SEAFOOD CO";
        int left = jdbc.update("UPDATE txn SET category_id = NULL, category_source = NULL, categorized_at = NULL "
                + "WHERE merchant = ?", merchant);
        try {
            assertThat(left).as("the grocer the run left for review").isEqualTo(56);
            OutboundTurn turn = turns.start();
            TurnEvidence evidence = evidence(turn, "get_yearly_totals", groceries);
            JsonNode envelope = json.readTree(evidence.results().getFirst().outcome().json());

            assertThat(text(envelope.get("result").get("total").get("spent"))).as("the owner's figure")
                    .isEqualTo("116516.49");
            assertThat(envelope.get("result").get("total").get("spentCount").asInt()).isEqualTo(1869);
            assertThat(list(envelope.get("dataNotes"))).singleElement().satisfies(note -> {
                assertThat(text(note.get("type"))).isEqualTo("UNCATEGORIZED_IN_NO_CATEGORY_TOTAL");
                assertThat(note.get("count").asInt()).isEqualTo(56);
                assertThat(text(note.get("from"))).isEqualTo("2016-01");
                assertThat(text(note.get("to"))).isEqualTo("2026-12");
                assertThat(note.has("account")).isFalse();
            });
            // the count may be said: it is a figure of this turn
            AnswerCheck check = grounding.check("You spent $116,516.49 on groceries across 1,869 transactions ["
                    + text(envelope.get("result").get("total").get("ref")) + "]. 56 transactions in those years "
                    + "have no category yet, so the total may be short.", evidence);
            assertThat(check.ungrounded()).isEmpty();

            // every result that is a category's figures says so, each for its own months: a year the grocer is in
            String y = jdbc.queryForObject("SELECT to_char(max(txn_date), 'YYYY') FROM txn WHERE merchant = ?",
                    String.class, merchant);
            String before = String.valueOf(Integer.parseInt(y) - 1);
            String ym = jdbc.queryForObject("SELECT to_char(max(txn_date), 'YYYY-MM') FROM txn WHERE merchant = ?",
                    String.class, merchant);
            for (String[] call : new String[][] {
                    {"get_category_totals", "{\"from\": \"" + y + "-01\", \"to\": \"" + y + "-12\", \"category\": \"Groceries\"}"},
                    {"get_category_totals", "{\"from\": \"" + y + "-01\", \"to\": \"" + y + "-12\"}"},
                    {"get_trends", "{\"month\": \"" + ym + "\", \"category\": \"Groceries\"}"},
                    {"get_top_merchants", "{\"from\": \"" + y + "-01\", \"to\": \"" + y + "-12\", \"category\": \"Groceries\", \"limit\": 5}"},
                    {"list_transactions", "{\"from\": \"" + y + "-01\", \"to\": \"" + y + "-12\", \"category\": \"Groceries\", \"limit\": 5}"},
                    {"compare_periods", "{\"measure\": \"CATEGORY_SPENT\", \"category\": \"Groceries\", "
                            + "\"a\": {\"from\": \"" + y + "-01\", \"to\": \"" + y + "-12\"}, \"b\": {\"from\": \"" + before + "-01\", \"to\": \"" + before + "-12\"}}"}}) {
                ToolOutcome outcome = call(turns.start(), call[0], call[1]);
                assertThat(outcome.status()).as(call[0]).isEqualTo(ToolStatus.OK);
                List<JsonNode> notes = list(json.readTree(outcome.json()).path("dataNotes")).stream()
                        .filter(n -> "UNCATEGORIZED_IN_NO_CATEGORY_TOTAL".equals(text(n.get("type")))).toList();
                assertThat(notes).as(call[0] + " " + call[1]).hasSize(call[0].equals("compare_periods") ? 2 : 1)
                        .allSatisfy(n -> assertThat(n.get("count").asInt()).isBetween(1, 56));
            }
            // and one that is no category's figures does not
            for (String[] call : new String[][] {{"get_yearly_totals", "{}"}, {"get_month_totals", "{}"},
                    {"get_category_totals", "{\"month\": \"" + y + "-06\", \"uncategorized\": true}"},
                    {"list_transactions", "{\"month\": \"" + y + "-06\", \"limit\": 5}"}}) {
                assertThat(call(turns.start(), call[0], call[1]).json()).as(call[0])
                        .doesNotContain("UNCATEGORIZED_IN_NO_CATEGORY_TOTAL");
            }
        } finally {
            jdbc.update("UPDATE txn SET category_id = (SELECT id FROM category WHERE name = 'Groceries'), "
                    + "category_source = 'USER', categorized_at = now() WHERE merchant = ?", merchant);
        }
        assertThat(call(turns.start(), "get_yearly_totals", groceries).json()).as("put back as it was")
                .isEqualTo(categorized.json());
    }

    // ------------------------------------------------------------------ the size of a call

    /**
     * What every model call carries before any tool result, on ten years (docs/plans/phase-10.md §17.7): the system
     * prompt, the context block and the thirteen tool definitions, in the loop's own estimate (three characters a
     * token, {@code TokenEstimate}). One whole 8 KB result must fit beside it under
     * {@code max-input-tokens-per-call}, or the loop removes that result entire (§15.7). Printed, so each step that
     * changes a definition or the prompt can report the figure before and after.
     */
    @Test
    void theFixedPartOfACallLeavesRoomForOneWholeResult() {
        OutboundTurn turn = turns.start();
        List<org.springframework.ai.chat.messages.Message> start = prompt.start(
                guard.check(context.build(turn, TODAY), turn), ChatHistory.NONE,
                guard.checkText("How much did I spend on rideshares in the last 5 years?"));
        List<ToolRegistry.Definition> definitions = registry.definitions(CategoryNamesQuery.sorted(turn.categories()));
        int definitionChars = definitions.stream()
                .mapToInt(d -> d.name().length() + d.description().length() + d.inputSchema().length()).sum();
        ToolRegistry.Definition yearly = definitions.stream().filter(d -> d.name().equals("get_yearly_totals"))
                .findFirst().orElseThrow();
        int fixed = TokenEstimate.of(start, definitionChars);
        int result = (com.finalysis.chat.outbound.ToolResultWriter.MAX_BYTES + TokenEstimate.CHARS_PER_TOKEN - 1)
                / TokenEstimate.CHARS_PER_TOKEN + TokenEstimate.PER_MESSAGE;

        System.out.println("Edition 2: a call's fixed part is " + fixed + " estimated tokens (system prompt "
                + start.get(0).getText().length() + " characters, context block " + start.get(1).getText().length()
                + ", 13 tool definitions " + definitionChars + ", of which get_yearly_totals "
                + (yearly.name().length() + yearly.description().length() + yearly.inputSchema().length())
                + "); with one whole result " + (fixed + result) + " of " + limits.maxInputTokensPerCall());
        // each definition's size, and the text itself in target/, for a step that trims them (10-15) to report
        StringBuilder text = new StringBuilder();
        for (ToolRegistry.Definition d : definitions) {
            System.out.println("Edition 2 definition " + d.name() + ": "
                    + (d.name().length() + d.description().length() + d.inputSchema().length()) + " characters (description "
                    + d.description().length() + ", schema " + d.inputSchema().length() + ")");
            text.append("== ").append(d.name()).append('\n').append(d.description()).append('\n')
                    .append(d.inputSchema()).append("\n\n");
        }
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("target", "edition-2-tool-definitions.txt"), text);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertThat(fixed + result).as("the fixed part and one whole 8 KB result, in estimated tokens")
                .isLessThanOrEqualTo(limits.maxInputTokensPerCall());
        assertThat(limits.maxInputTokensPerCall() + limits.maxOutputTokens()).as("inside the 14B's context window")
                .isLessThanOrEqualTo(16_384);
    }

    // ------------------------------------------------------------------ the size cap

    /**
     * §15.6, answer 5: a result cut to the 8 KB cap says so, on every tool. One writer cuts them all
     * ({@code ToolResultWriter}); this runs each tool at its widest on ten years and reads the flag from the JSON the
     * model gets. Results that are cut on edition 2 are listed, to be measured in the after runs, not fixed here.
     */
    @Test
    void aResultCutToTheSizeCapSaysSoOnEveryTool() {
        OutboundTurn turn = turns.start();
        String last24 = "\"from\": \"2024-10\", \"to\": \"2026-09\"";
        List<ToolCall> widest = List.of(
                new ToolCall("get_month_totals", "{" + last24 + "}"),
                new ToolCall("get_account_totals", "{" + last24 + "}"),
                new ToolCall("get_category_totals", "{" + last24 + "}"),
                new ToolCall("get_top_merchants", "{\"limit\": 20}"),
                new ToolCall("get_trends", "{}"),
                new ToolCall("compare_periods", "{\"measure\": \"NET\", \"a\": {" + last24 + "}, \"b\": {\"from\": "
                        + "\"2022-10\", \"to\": \"2024-09\"}}"),
                new ToolCall("list_transactions", "{\"limit\": 25}"),
                new ToolCall("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
                new ToolCall("get_alerts", "{\"limit\": 20}"),
                new ToolCall("get_data_coverage", "{}"),
                new ToolCall("search_transactions", "{\"query\": \"mortgage\", \"limit\": 10}"),
                new ToolCall("get_merchant_totals", "{\"merchants\": [\"" + MORTGAGE + "\", \"" + CAR_LOAN + "\"]}"),
                new ToolCall("get_yearly_totals", "{\"fromYear\": 2000, \"toYear\": 2029}"));
        assertThat(widest).extracting(ToolCall::name).doesNotHaveDuplicates().hasSize(13);

        List<String> cut = new ArrayList<>();
        for (ToolCall call : widest) {
            ToolOutcome outcome = executor.execute(call, turn);
            assertThat(outcome.status()).as(call.name()).isEqualTo(ToolStatus.OK);
            JsonNode envelope = json.readTree(outcome.json());
            assertThat(envelope.path("shortened").asBoolean(false)).as("%s: the result says whether it was cut",
                    call.name()).isEqualTo(outcome.shortened());
            assertThat(outcome.json().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).as(call.name())
                    .isLessThanOrEqualTo(com.finalysis.chat.outbound.ToolResultWriter.MAX_BYTES + 20);
            if (outcome.shortened()) {
                cut.add(call.name());
            }
        }
        System.out.println("Edition 2: results cut to the 8 KB cap at their widest: " + cut);
        assertThat(cut).as("ten years do cut some results; each said so above").contains("get_trends");
        assertThat(cut).as("thirty years of yearly totals fit").doesNotContain("get_yearly_totals");
    }
}
