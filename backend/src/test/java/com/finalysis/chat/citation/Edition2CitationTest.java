package com.finalysis.chat.citation;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.analytics.MonthRange;
import com.finalysis.analytics.DrillDownService;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.chat.ToolCall;
import com.finalysis.chat.ToolExecutor;
import com.finalysis.chat.ToolOutcome;
import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.citation.CitationResolver.CitedAnswer;
import com.finalysis.chat.outbound.OutboundTurn;
import com.finalysis.chat.outbound.OutboundTurnFactory;
import com.finalysis.chat.tool.FigureBasis;
import com.finalysis.chat.tool.RefRegistry;
import com.finalysis.chat.tool.ToolParam;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
 * Citations at ten years of data (docs/plans/phase-10.md §14, the citation finding): every ref any tool issues on
 * edition 2 of the sample data resolves to a citation, whatever range it names. Six months of data could never show
 * what this guards: a recurring series cites the months of its first to its last charge, which no range bound covers,
 * and on edition 2 a subscription runs for ten years. No model: the calls are the test's, with every tool at its
 * widest.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Tag(BuildLevels.SLOW)
class Edition2CitationTest {

    private static final String DRILL_DOWN = "/api/analytics/transactions";
    private static final String LAST_24 = "\"from\": \"2024-10\", \"to\": \"2026-09\"";

    private final MockMvc mockMvc;
    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final ToolExecutor executor;
    private final OutboundTurnFactory turns;
    private final CitationResolver citations;
    private final DrillDownService drillDowns;

    Edition2CitationTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper json,
                         ToolExecutor executor, OutboundTurnFactory turns, CitationResolver citations,
                         DrillDownService drillDowns) {
        this.drillDowns = drillDowns;
        this.mockMvc = mockMvc;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, json);
        this.jdbc = jdbc;
        this.executor = executor;
        this.turns = turns;
        this.citations = citations;
    }

    @BeforeAll
    void importEdition2() throws Exception {
        sample.applyAnswerKey(jdbc, sample.load());
    }

    @AfterAll
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    /** Every tool at its widest: no period where a tool then covers all it may, else the longest range it accepts. */
    private List<ToolCall> widestCalls() {
        List<String> merchants = jdbc.queryForList("SELECT merchant FROM txn WHERE merchant IS NOT NULL AND amount < 0 "
                + "AND NOT is_transfer GROUP BY merchant ORDER BY count(*) DESC, merchant LIMIT 2", String.class);
        String named = merchants.stream().map(m -> "\"" + m + "\"").collect(Collectors.joining(", "));
        return List.of(
                new ToolCall("get_month_totals", "{" + LAST_24 + "}"),
                new ToolCall("get_account_totals", "{" + LAST_24 + "}"),
                new ToolCall("get_category_totals", "{" + LAST_24 + "}"),
                new ToolCall("get_top_merchants", "{\"limit\": 20}"),
                new ToolCall("get_trends", "{\"month\": \"2026-09\"}"),
                new ToolCall("compare_periods", "{\"measure\": \"NET\", \"a\": {" + LAST_24 + "}, "
                        + "\"b\": {\"from\": \"2022-10\", \"to\": \"2024-09\"}}"),
                new ToolCall("list_transactions", "{\"limit\": 10}"),
                new ToolCall("list_transactions", "{" + LAST_24 + ", \"measure\": \"SPENT\", \"limit\": 5}"),
                new ToolCall("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
                new ToolCall("get_alerts", "{\"limit\": 20}"),
                new ToolCall("get_data_coverage", "{}"),
                new ToolCall("search_transactions", "{\"query\": \"mortgage\", \"limit\": 10}"),
                new ToolCall("get_merchant_totals", "{\"merchants\": [" + named + "]}"),
                new ToolCall("get_yearly_totals", "{}"),
                new ToolCall("get_yearly_totals", "{\"fromYear\": 2020, \"toYear\": 2025, \"category\": \"Dining\"}"));
    }

    /** The months a ref's drill-downs span, by ref, for the refs that name a range. */
    private static Stream<MonthRange> ranges(RefRegistry.Target target) {
        return switch (target) {
            case RefRegistry.Series s -> Stream.of(new MonthRange(s.from(), s.to()));
            case RefRegistry.Cell c -> Stream.concat(c.drillDowns().stream(), c.figures().values().stream()
                            .flatMap(f -> f.terms().stream()).map(t -> t.drillDown()))
                    .filter(p -> p.containsKey("from") && p.containsKey("to"))
                    .map(p -> new MonthRange(YearMonth.parse(p.get("from")), YearMonth.parse(p.get("to"))));
            default -> Stream.empty();
        };
    }

    @Test
    void everyRefOfEveryToolResolvesAndOnlyASeriesNamesMoreMonthsThanARangeMay() {
        OutboundTurn turn = turns.start();
        Map<String, String> toolOfRef = new LinkedHashMap<>();
        for (ToolCall call : widestCalls()) {
            int before = turn.refs().size();
            ToolOutcome outcome = executor.execute(call, turn);
            assertThat(outcome.status()).as(call.name() + " " + call.arguments()).isEqualTo(ToolStatus.OK);
            List<String> issued = turn.refs().issuedRefs();
            issued.subList(before, issued.size()).forEach(ref -> toolOfRef.put(ref, call.name()));
        }
        assertThat(Set.copyOf(toolOfRef.values())).as("tools that issued refs").hasSizeGreaterThanOrEqualTo(10);

        Set<String> toolsWithLongRanges = new TreeSet<>();
        List<String> longSeries = new ArrayList<>();
        toolOfRef.forEach((ref, tool) -> {
            if (ranges(turn.refs().target(ref).orElseThrow()).anyMatch(r -> r.length() > ToolParam.MAX_MONTHS)) {
                toolsWithLongRanges.add(tool);
                longSeries.add(ref);
            }
        });
        assertThat(toolsWithLongRanges).as("a recurring series names its own months, and the yearly totals' total row "
                + "the whole range (step 10-10); every other ref's range passed the tools' bound of "
                + ToolParam.MAX_MONTHS).containsExactly("get_recurring_charges", "get_yearly_totals");

        String everyMarker = toolOfRef.keySet().stream().map(ref -> "[" + ref + "]").collect(Collectors.joining(" "));
        CitedAnswer cited = citations.citeFallback("Everything: " + everyMarker, turn.refs());

        assertThat(cited.dropped()).isZero();
        // one citation per source (step 10-12a): two totals over the same rows are listed once, under one number
        long sources = toolOfRef.keySet().stream().map(ref -> turn.refs().target(ref).orElseThrow())
                .map(target -> target instanceof RefRegistry.Cell c ? (Object) Set.copyOf(c.drillDowns()) : target)
                .distinct().count();
        assertThat(cited.citations()).hasSize((int) sources);
        assertThat(sources).isLessThanOrEqualTo(toolOfRef.size());
        assertThat(cited.text()).as("every ref was given a number").doesNotContainPattern("\\[[tcas]\\d+");
        System.out.println("Edition 2: " + toolOfRef.size() + " refs cite " + sources + " sources");
        List<Citation.Series> series = cited.citations().stream()
                .filter(Citation.Series.class::isInstance).map(Citation.Series.class::cast).toList();
        assertThat(series).isNotEmpty().allSatisfy(s -> {
            assertThat(s.drillDown().count()).as(s.merchant() + ": its charges are listed").isGreaterThanOrEqualTo(3);
            assertThat(s.drillDown().sampleTxns()).isNotEmpty();
        });
        System.out.println("Edition 2: " + longSeries.size() + " of " + series.size() + " recurring series span more "
                + "than " + ToolParam.MAX_MONTHS + " months; in months: " + series.stream()
                .map(s -> new MonthRange(YearMonth.parse(s.drillDown().params().get("from")),
                        YearMonth.parse(s.drillDown().params().get("to"))).length()).sorted().toList());
        assertThat(series.stream().map(s -> new MonthRange(YearMonth.parse(s.drillDown().params().get("from")),
                YearMonth.parse(s.drillDown().params().get("to"))).length()).max(Integer::compare).orElseThrow())
                .as("the longest cited series, in months").isGreaterThan(100);
    }

    /**
     * Step 10-10 (docs/plans/phase-10.md §15.2 c): every figure of every yearly row, and of the total over the whole
     * range, is the sum its citation claims: sign × the net (or the count) of each drill-down's total, over a year's
     * twelve months or the ten years.
     */
    @Test
    void everyYearlyFigureIsTheSumOfItsDrillDowns() {
        JsonMapper json = JsonMapper.builder().build();
        for (String arguments : List.of("{}", "{\"fromYear\": 2020, \"toYear\": 2025, \"category\": \"Dining\"}",
                "{\"merchants\": [\"NETFLIX.COM\"]}", "{\"merchants\": [\"NETFLIX.COM\", \"SPOTIFY USA\"]}",
                "{\"account\": \"CARD-1\", \"fromYear\": 2019, \"toYear\": 2021}")) {
            OutboundTurn turn = turns.start();
            ToolOutcome outcome = executor.execute(new ToolCall("get_yearly_totals", arguments), turn);
            assertThat(outcome.status()).as(arguments).isEqualTo(ToolStatus.OK);
            JsonNode result = json.readTree(outcome.json()).get("result");
            List<JsonNode> rows = new ArrayList<>();
            result.get("years").forEach(rows::add);
            rows.add(result.get("total"));
            int checked = 0;
            for (JsonNode row : rows) {
                RefRegistry.Cell cell = (RefRegistry.Cell) turn.refs().target(row.get("ref").asString()).orElseThrow();
                for (String field : List.of("spent", "received", "net", "count")) {
                    FigureBasis basis = cell.figures().get(field);
                    assertThat(basis.relation()).isEqualTo(FigureBasis.Relation.SUM);
                    java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
                    for (FigureBasis.Term term : basis.terms()) {
                        var total = drillDowns.transactionsOverAnyRange(CitationResolver.filter(term.drillDown())).total();
                        java.math.BigDecimal part = basis.component() == FigureBasis.Component.COUNT
                                ? java.math.BigDecimal.valueOf(total.count()) : total.net();
                        sum = sum.add(part.multiply(java.math.BigDecimal.valueOf(term.sign())));
                    }
                    assertThat(sum).as("%s %s of %s", arguments, field, cell.label())
                            .isEqualByComparingTo(new java.math.BigDecimal(row.get(field).asString()));
                    checked++;
                }
            }
            assertThat(checked).as(arguments).isGreaterThanOrEqualTo(16);
        }
    }

    /** What the citation's link and the Recurring tab's "its charges" open: the same parameters, over the API. */
    @Test
    void aSeriesDrillDownOpensOverTheApiWhateverItsLength() throws Exception {
        OutboundTurn turn = turns.start();
        assertThat(executor.execute(new ToolCall("get_recurring_charges", "{\"status\": \"ALL\", \"limit\": 25}"),
                turn).status()).isEqualTo(ToolStatus.OK);
        String markers = turn.refs().issuedRefs().stream().map(ref -> "[" + ref + "]").collect(Collectors.joining());
        Citation.DrillDown longest = citations.citeFallback(markers, turn.refs()).citations().stream()
                .map(c -> ((Citation.Series) c).drillDown())
                .max((a, b) -> Integer.compare(a.count(), b.count())).orElseThrow();
        assertThat(longest.path()).isEqualTo(DRILL_DOWN);

        var request = get(DRILL_DOWN).param("size", "5");
        longest.params().forEach(request::param);
        mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.range.from").value(longest.params().get("from")))
                .andExpect(jsonPath("$.range.to").value(longest.params().get("to")))
                .andExpect(jsonPath("$.total.count").value(longest.count()))
                .andExpect(jsonPath("$.items.length()").value(5));
    }
}
