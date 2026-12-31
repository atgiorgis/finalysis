package com.finalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.ai.outbound.OutboundPayloadGuard;
import com.finalysis.ai.outbound.RedactionContext;
import com.finalysis.ai.outbound.RedactionContextQuery;
import com.finalysis.ai.outbound.Redactor;
import com.finalysis.alert.Alert;
import com.finalysis.alert.AlertDetails;
import com.finalysis.alert.AlertQueryService;
import com.finalysis.analytics.CategoryTotalsResponse;
import com.finalysis.analytics.CategoryTotalsService;
import com.finalysis.analytics.CoverageService;
import com.finalysis.analytics.MonthFlagType;
import com.finalysis.analytics.MonthTotals;
import com.finalysis.analytics.MonthlyTotalsService;
import com.finalysis.analytics.RecurringCharge;
import com.finalysis.analytics.RecurringChargesService;
import com.finalysis.analytics.RecurringStatus;
import com.finalysis.analytics.RecurringStatusFilter;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.analytics.TxnBucket;
import com.finalysis.analytics.YearlyTotalsResponse;
import com.finalysis.analytics.YearlyTotalsService;
import com.finalysis.support.BuildLevels;
import com.finalysis.support.DecemberDemoPack;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import com.finalysis.tax.TaxExportService;
import com.finalysis.tax.TaxFilter;
import com.finalysis.tax.TaxMarkService;
import com.finalysis.tax.TaxType;
import com.finalysis.transfer.CompetingCandidateQuery;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The December 2026 demo pack (docs/plans/phase-10.md §27) imported for real, after edition 2: the catch-up as
 * {@code scripts/load-sample-data.sh --catch-up} sends it (each file's period, the cards' balances), then the six
 * December files as the Import tab's batch sends them (the file and nothing else, by account and period, the new
 * card's account created first). Held to the generator's answer key: every statement's balances, what the rules
 * categorize and what they leave, the transfer pairs and the one rival, the alerts, the totals and the answers to
 * the key's questions. Since step 10-25 (§31) December is a complete month by the app's own rule, the subscription
 * that stopped is listed as ended, and the year's tax export is the key's. No model is called.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Tag(BuildLevels.SLOW)
class DecemberDemoImportTest {

    private static final String FIRST_DAY = "2026-10-01";

    private final MockMvc mockMvc;
    private final JsonMapper jsonMapper;
    private final ImportTestSupport support;
    private final SampleDataImport edition2;
    private final JdbcTemplate jdbc;
    private final AlertQueryService alerts;
    private final MonthlyTotalsService monthly;
    private final CategoryTotalsService categories;
    private final YearlyTotalsService yearly;
    private final TaxMarkService taxMarks;
    private final CompetingCandidateQuery competing;
    private final Redactor redactor;
    private final OutboundPayloadGuard guard;
    private final RedactionContextQuery contextQuery;
    private final CoverageService coverage;
    private final RecurringChargesService recurring;
    private final TaxExportService taxExport;

    DecemberDemoImportTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper,
                           AlertQueryService alerts, MonthlyTotalsService monthly, CategoryTotalsService categories,
                           YearlyTotalsService yearly, TaxMarkService taxMarks, CompetingCandidateQuery competing,
                           Redactor redactor, OutboundPayloadGuard guard, RedactionContextQuery contextQuery,
                           CoverageService coverage, RecurringChargesService recurring, TaxExportService taxExport) {
        this.mockMvc = mockMvc;
        this.jsonMapper = jsonMapper;
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.edition2 = SampleEdition2.importer(support, jsonMapper);
        this.jdbc = jdbc;
        this.alerts = alerts;
        this.monthly = monthly;
        this.categories = categories;
        this.yearly = yearly;
        this.taxMarks = taxMarks;
        this.competing = competing;
        this.redactor = redactor;
        this.guard = guard;
        this.contextQuery = contextQuery;
        this.coverage = coverage;
        this.recurring = recurring;
        this.taxExport = taxExport;
    }

    @BeforeEach
    void databaseHasNoStatements() {
        assertThat(support.count("SELECT count(*) FROM statement")).isZero();
    }

    @AfterEach
    void deleteAccounts() {
        support.deleteCreatedAccounts();
    }

    @Test
    void afterEdition2AndTheCatchUpTheDecemberFilesGiveWhatTheAnswerKeySays() throws Exception {
        JsonNode expected = DecemberDemoPack.expected();
        List<String[]> key = DecemberDemoPack.answerKey();

        // Edition 2, with its own key's categories: the history the December alerts are measured against.
        Map<String, Long> accounts = new LinkedHashMap<>(edition2.load());
        edition2.applyAnswerKey(jdbc, accounts);
        int before = support.count("SELECT count(*) FROM txn");

        // The catch-up, as the loader's --catch-up sends it.
        for (String[] entry : DecemberDemoPack.catchUp()) {
            Map<String, String> params = new LinkedHashMap<>(Map.of("periodStart", entry[2], "periodEnd", entry[3]));
            if (entry[1].equals("apex-visa") || entry[1].equals("summit-card")) {
                params.putAll(Map.of("openingBalance", entry[4], "closingBalance", entry[5]));
            }
            support.upload(accounts.get(entry[1]), entry[0].substring(entry[0].lastIndexOf('/') + 1),
                    DecemberDemoPack.file("catch-up/" + entry[0]), params).andExpect(status().isCreated());
        }
        assertThat(support.count("SELECT count(*) FROM statement WHERE period_start >= ?::date AND "
                + "(balance_check <> 'PASSED' OR status <> 'RECONCILED')", "2026-10-01"))
                .as("every catch-up statement reconciles").isZero();

        // December, as a batch on the Import tab: the new card's account first, then each file and nothing else.
        String[] opened = DecemberDemoPack.newAccount();
        JsonNode unknown = jsonMapper.readTree(mockMvc.perform(multipart("/api/imports/check").file(
                new MockMultipartFile("file", DecemberDemoPack.december().getLast()[0], "application/octet-stream",
                        DecemberDemoPack.file("december/" + DecemberDemoPack.december().getLast()[0]))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(unknown.has("accountId")).as("the new card's file has no account to be suggested yet").isFalse();
        accounts.put(opened[0], support.account(AccountType.valueOf(opened[3]), opened[4], opened[1], opened[2]));
        for (String[] file : DecemberDemoPack.december()) {
            // What the batch's list shows first: the account suggested for the file, and why.
            JsonNode check = jsonMapper.readTree(mockMvc.perform(multipart("/api/imports/check").file(
                    new MockMultipartFile("file", file[0], "application/octet-stream",
                            DecemberDemoPack.file("december/" + file[0])))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            assertThat(check.get("accountId").longValue()).as("%s: the account suggested", file[0])
                    .isEqualTo(accounts.get(file[1]));
            assertThat(check.get("matchedBy").stringValue()).as(file[0]).isEqualTo(file[10]);
            assertThat(check.has("problem")).as("%s: %s", file[0], check).isFalse();
            support.upload(accounts.get(file[1]), file[0], DecemberDemoPack.file("december/" + file[0]))
                    .andExpect(status().isCreated());
            Map<String, Object> statement = jdbc.queryForMap("""
                    SELECT status, balance_check, period_start::text AS period_start, period_end::text AS period_end,
                           closing_balance, import_warnings::text AS warnings
                    FROM statement WHERE account_id = ? AND source_file_name = ?""", accounts.get(file[1]), file[0]);
            assertThat(statement.get("period_start")).as("%s: the period the Import tab reads", file[0])
                    .isEqualTo(file[3]);
            assertThat(statement.get("period_end")).as(file[0]).isEqualTo(file[4]);
            assertThat(statement.get("status")).as("%s needs no review: %s", file[0], statement.get("warnings"))
                    .isNotEqualTo("NEEDS_REVIEW");
            if (file[1].startsWith("northfield")) {
                // The bank files print a running balance: they reconcile by themselves, to the key's closing balance.
                assertThat(statement.get("balance_check")).as(file[0]).isEqualTo("PASSED");
                assertThat((BigDecimal) statement.get("closing_balance")).isEqualByComparingTo(file[6]);
            } else {
                // A card's CSV prints no balance and the batch sends none; the new card has no statement before.
                assertThat(statement.get("balance_check")).as(file[0]).isEqualTo("UNVERIFIED");
            }
        }
        assertThat(support.count("SELECT count(*) FROM statement WHERE balance_check = 'FAILED'")).isZero();
        assertThat(support.count("SELECT count(*) FROM unparsed_upload")).isZero();
        assertThat(support.count("SELECT count(*) FROM txn") - before).as("every row of the pack is in")
                .isEqualTo(key.size());

        // The rules, before anything else touches the categories: what they know, and what they leave.
        for (String[] row : key) {
            List<String> category = jdbc.queryForList("""
                    SELECT coalesce(c.name, '') FROM txn t LEFT JOIN category c ON c.id = t.category_id
                    WHERE t.account_id = ? AND t.txn_date = ?::date AND t.raw_description = ? AND t.amount = ?::numeric
                    """, String.class, accounts.get(row[1]), row[2], row[3], row[4]);
            assertThat(category).as("the key's row is imported: %s %s %s", row[1], row[2], row[3]).isNotEmpty();
            assertThat(category).as("%s: the rules %s", row[3], row[8].equals("yes") ? "know it" : "leave it")
                    .containsOnly(row[8].equals("yes") ? row[5] : "");
        }

        transfersLinkAsTheKeySays(expected, key, accounts);
        everyMerchantMayBeSentOrIsWithheld();

        // The key's categories on the pack's rows; the three without one stay as they are.
        for (String[] row : key) {
            if (!row[5].isEmpty()) {
                jdbc.update("""
                        UPDATE txn SET category_id = (SELECT id FROM category WHERE name = ?), category_source = 'USER',
                                       category_rule_id = NULL, categorized_at = now()
                        WHERE account_id = ? AND txn_date = ?::date AND raw_description = ? AND amount = ?::numeric
                        """, row[5], accounts.get(row[1]), row[2], row[3], row[4]);
            }
        }
        assertThat(support.count("SELECT count(*) FROM txn WHERE category_id IS NULL")).isEqualTo(3);

        alertsAreTheKeys(expected);
        totalsAreTheKeys(expected);
        recurringChargesAreTheKeys(expected, accounts);
        answersAreTheKeys(expected.get("answers"), accounts);
        theYearsTaxExportIsTheKeys(expected.get("taxExport"));
    }

    /**
     * The card's statements run to the 31st, more than 45 days after the last charge of the subscription that
     * stopped: it is listed as ended, and the others charged in December stay active.
     */
    private void recurringChargesAreTheKeys(JsonNode expected, Map<String, Long> accounts) {
        List<RecurringCharge> series = recurring.recurring(Optional.of(accounts.get("apex-visa")),
                RecurringStatusFilter.ALL, 100).items();
        for (JsonNode ended : expected.get("recurringEnded")) {
            String name = ended.stringValue().split(" ")[0];
            assertThat(series).filteredOn(c -> c.merchant().toUpperCase().contains(name)).as(name)
                    .isNotEmpty().allMatch(c -> c.status() == RecurringStatus.ENDED);
        }
        assertThat(expected.get("recurringEnded")).hasSize(1);
        for (String name : List.of("NETFLIX", "GOOGLE", "CINEMORA")) {
            assertThat(series).filteredOn(c -> c.merchant().toUpperCase().contains(name)
                    && c.lastDate().getYear() == 2026 && c.lastDate().getMonthValue() == 12).as(name)
                    .isNotEmpty().allMatch(c -> c.status() == RecurringStatus.ACTIVE);
        }
    }

    /** After the donation is marked (the last of the answers): the 2026 export holds it and nothing else. */
    private void theYearsTaxExportIsTheKeys(JsonNode key) {
        List<String> lines = taxExport.csv(key.get("year").intValue()).lines().toList();
        List<String> rows = lines.stream().filter(line -> line.startsWith(key.get("year").intValue() + "-")).toList();
        assertThat(rows).hasSize(key.get("transactions").intValue());
        assertThat(rows).allMatch(row -> row.contains(",-" + key.get("total").stringValue() + ","));
        assertThat(lines.stream().filter(line -> !rows.contains(line) && line.contains(key.get("total").stringValue())))
                .as("the export's totals carry the key's total: %s", lines).isNotEmpty();
    }

    private void transfersLinkAsTheKeySays(JsonNode expected, List<String[]> key, Map<String, Long> accounts) {
        assertThat(support.count("SELECT count(*) FROM txn WHERE is_transfer AND txn_date >= ?::date", FIRST_DAY))
                .as("exactly the key's transfers are linked")
                .isEqualTo((int) key.stream().filter(c -> c[6].equals("true")).count());
        for (JsonNode pair : expected.get("transfers")) {
            assertThat(support.count("""
                    SELECT count(*) FROM transfer_link l
                    JOIN txn o ON o.id = l.out_txn_id JOIN txn i ON i.id = l.in_txn_id
                    WHERE l.status = 'MATCHED' AND o.account_id = ? AND o.txn_date = ?::date AND i.account_id = ?
                      AND i.txn_date = ?::date AND i.amount = ?::numeric AND o.amount = -i.amount
                    """, accounts.get(pair.get("outAccount").stringValue()), pair.get("outDate").stringValue(),
                    accounts.get(pair.get("inAccount").stringValue()), pair.get("inDate").stringValue(),
                    pair.get("amount").stringValue())).as("linked: %s", pair).isEqualTo(1);
        }
        // The rival: the train tickets' reversal is no transfer, and the review queue has it against the link.
        JsonNode rival = expected.get("rival");
        Long reversal = jdbc.queryForObject("""
                SELECT id FROM txn WHERE account_id = ? AND txn_date = ?::date AND raw_description = ?
                  AND amount = ?::numeric AND NOT is_transfer
                """, Long.class, accounts.get(rival.get("account").stringValue()), rival.get("date").stringValue(),
                rival.get("description").stringValue(), rival.get("amount").stringValue());
        assertThat(competing.find(5)).as("one rival, and it is the reversal")
                .singleElement().satisfies(found -> {
                    assertThat(found.pair().in().txnId()).isEqualTo(reversal);
                    assertThat(found.pair().out().effectiveDate()).hasToString(
                            rival.get("transferOutDate").stringValue());
                });
    }

    /** As {@code SampleEdition2ImportTest} holds edition 2: redaction and the outbound guard, merchant by merchant. */
    private void everyMerchantMayBeSentOrIsWithheld() {
        RedactionContext context = contextQuery.load();
        List<String> held = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        jdbc.query("SELECT DISTINCT merchant, counterparty, raw_description FROM txn WHERE NOT is_transfer "
                + "AND txn_date >= '" + FIRST_DAY + "'", rs -> {
            String merchant = rs.getString("merchant");
            if (redactor.isPersonToPerson(merchant, rs.getString("counterparty"))) {
                held.add(rs.getString("raw_description"));
                return;
            }
            String outbound = redactor.redact(merchant, context);
            if (outbound == null || !guard.allowsMerchant(outbound, context)) {
                refused.add(rs.getString("raw_description") + " -> " + outbound);
            }
        });
        assertThat(refused).as("every other merchant may be sent once redacted").isEmpty();
        assertThat(new TreeSet<>(held)).containsExactlyElementsOf(new TreeSet<>(DecemberDemoPack.withheld()));
    }

    private void alertsAreTheKeys(JsonNode expected) {
        List<Alert> found = alerts.alerts(Optional.of(YearMonth.of(2026, 10)), Optional.of(YearMonth.of(2026, 12)),
                Optional.empty(), Optional.empty(), false, 100).items();
        List<String> raised = found.stream().map(a -> String.join(" | ", a.type().name(), a.month().toString(),
                subject(a), a.basis().observed().value(),
                a.basis().baseline() == null ? "" : a.basis().baseline().value())).sorted().toList();
        List<String> keys = new ArrayList<>();
        for (JsonNode alert : expected.get("alerts")) {
            keys.add(String.join(" | ", alert.get("type").stringValue(), alert.get("month").stringValue(),
                    alert.get("subject").stringValue(), alert.get("observed").stringValue(),
                    alert.has("baseline") ? alert.get("baseline").stringValue() : ""));
        }
        assertThat(raised).as("the alerts of October to December, with what each observed and compared it with")
                .containsExactlyElementsOf(keys.stream().sorted().toList());
        assertThat(found).extracting(a -> a.type().name()).contains("CATEGORY_SPIKE", "LARGE_TRANSACTION",
                "POSSIBLE_DUPLICATE", "RECURRING_PRICE_INCREASE", "NEW_RECURRING");
    }

    /** The category for a spike; otherwise the raw description of the alert's first txn, as the key names it. */
    private String subject(Alert alert) {
        if (alert.details() instanceof AlertDetails.CategorySpike spike) {
            return spike.category().name();
        }
        return jdbc.queryForObject("SELECT raw_description FROM txn WHERE id = ?", String.class,
                alert.txns().getFirst().id());
    }

    private void totalsAreTheKeys(JsonNode expected) {
        List<MonthTotals> months = monthly.months(Optional.of(YearMonth.of(2026, 10)),
                Optional.of(YearMonth.of(2026, 12)), Optional.empty()).months();
        assertThat(months).hasSize(3);
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal spending = BigDecimal.ZERO;
        for (MonthTotals month : months) {
            JsonNode key = expected.get("months").get(month.month().toString());
            assertThat(month.income()).as("%s income", month.month()).isEqualByComparingTo(text(key, "income"));
            assertThat(month.spending()).as("%s spending", month.month()).isEqualByComparingTo(text(key, "spending"));
            assertThat(month.net()).as("%s net", month.month()).isEqualByComparingTo(text(key, "net"));
            assertThat(month.refunds().net()).as("%s refunds", month.month()).isEqualByComparingTo(
                    text(key, "refunds"));
            income = income.add(month.income());
            spending = spending.add(month.spending());
        }
        assertThat(income).isEqualByComparingTo(text(expected.get("quarter"), "income"));
        assertThat(spending).isEqualByComparingTo(text(expected.get("quarter"), "spending"));
        // December is a complete month (step 10-25): every account's files cover every day of it. The months
        // before it are complete once the Apex statement file is in.
        assertThat(months).extracting(m -> m.coverage().name()).containsExactly("COMPLETE", "COMPLETE", "COMPLETE");
        assertThat(months.getLast().dataQuality().flags()).as("no account misses a day of December")
                .noneMatch(flag -> flag.type() == MonthFlagType.PARTIAL_COVERAGE);
        assertThat(coverage.months().latestCompleteMonth()).hasToString(expected.get("latestCompleteMonth")
                .stringValue());
        assertThat(expected.get("decemberCoverage").stringValue()).isEqualTo("COMPLETE");

        CategoryTotalsResponse december = categories.categories(Optional.of(YearMonth.of(2026, 12)),
                Optional.of(YearMonth.of(2026, 12)), Optional.empty(), Optional.empty(), false);
        Map<String, BigDecimal> byCategory = new TreeMap<>();
        for (CategoryTotalsResponse.Row row : december.rows()) {
            if (row.bucket() == TxnBucket.EXPENSE || row.bucket() == TxnBucket.REFUND) {
                byCategory.merge(row.category().name(), row.total().net(), BigDecimal::add);
            } else if (row.bucket() == TxnBucket.UNCATEGORIZED) {
                byCategory.merge("No category in the key", row.total().net(), BigDecimal::add);
            }
        }
        Map<String, BigDecimal> keys = new TreeMap<>();
        expected.get("months").get("2026-12").get("byCategory").properties()
                .forEach(e -> keys.put(e.getKey(), new BigDecimal(e.getValue().stringValue())));
        assertThat(byCategory).as("December's spending by category").usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(keys);
    }

    private void answersAreTheKeys(JsonNode answers, Map<String, Long> accounts) {
        // "What was my biggest purchase in December?"
        Map<String, Object> biggest = jdbc.queryForMap("""
                SELECT t.raw_description, -t.amount AS spent FROM txn t
                WHERE NOT t.is_transfer AND t.txn_date BETWEEN '2026-12-01' AND '2026-12-31' ORDER BY t.amount LIMIT 1
                """);
        assertThat(biggest.get("raw_description")).isEqualTo(text(answers.get("biggestPurchase"), "description"));
        assertThat((BigDecimal) biggest.get("spent")).isEqualByComparingTo(
                text(answers.get("biggestPurchase"), "amount"));

        // "How much did I spend on dining in 2026?" and "... on groceries since my data starts?"
        YearlyTotalsResponse dining = yearly.years(Optional.of(2026), Optional.of(2026), Optional.empty(),
                Optional.of(category("Dining")), List.of());
        assertThat(dining.total().spent()).isEqualByComparingTo(text(answers, "dining2026"));
        assertThat(dining.total().spentCount()).isEqualTo(answers.get("dining2026Count").intValue());
        YearlyTotalsResponse groceries = yearly.years(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of(category("Groceries")), List.of());
        assertThat(groceries.total().spent()).isEqualByComparingTo(text(answers, "groceriesAllTime"));
        assertThat(groceries.fromYear()).isEqualTo(2016);
        for (YearlyTotalsResponse.Year year : groceries.years()) {
            assertThat(year.spent()).as("groceries in %d", year.year()).isEqualByComparingTo(
                    text(answers.get("groceriesByYear"), String.valueOf(year.year())));
        }

        // "... groceries this month compared with last month?"
        CategoryTotalsResponse both = categories.categories(Optional.of(YearMonth.of(2026, 11)),
                Optional.of(YearMonth.of(2026, 12)), Optional.empty(), Optional.of(category("Groceries")), false);
        CategoryTotalsResponse.Row row = both.rows().stream().filter(r -> r.bucket() == TxnBucket.EXPENSE)
                .findFirst().orElseThrow();
        assertThat(row.months().get(0).flow().net().negate()).isEqualByComparingTo(text(answers, "groceriesLastMonth"));
        assertThat(row.months().get(1).flow().net().negate()).isEqualByComparingTo(text(answers, "groceriesThisMonth"));

        // "How much has my Netflix price gone up since 2017?": the first charge of 2017 and the latest.
        Long apex = accounts.get("apex-visa");
        assertThat(jdbc.queryForObject("SELECT -amount FROM txn WHERE account_id = ? AND raw_description = "
                + "'NETFLIX.COM' ORDER BY txn_date DESC LIMIT 1", BigDecimal.class, apex))
                .isEqualByComparingTo(text(answers, "netflixNow"));
        assertThat(jdbc.queryForObject("SELECT -amount FROM txn WHERE raw_description = 'NETFLIX.COM' "
                + "AND txn_date >= '2017-01-01' ORDER BY txn_date LIMIT 1", BigDecimal.class))
                .isEqualByComparingTo(text(answers, "netflixIn2017"));

        // "How much did I give to charity this year?": nothing until the donation is marked, then the donation.
        TaxFilter charity = TaxFilter.of(true, TaxType.CHARITABLE_DONATION);
        assertThat(yearly.years(Optional.of(2026), Optional.of(2026), Optional.empty(), Optional.empty(), List.of(),
                charity).total().count()).isZero();
        Long donation = jdbc.queryForObject("SELECT id FROM txn WHERE raw_description LIKE '%DONATION' "
                + "AND txn_date >= '2026-12-01'", Long.class);
        taxMarks.mark(donation, TaxType.CHARITABLE_DONATION, null);
        YearlyTotalsResponse given = yearly.years(Optional.of(2026), Optional.of(2026), Optional.empty(),
                Optional.empty(), List.of(), charity);
        assertThat(given.total().spent()).isEqualByComparingTo(text(answers, "charityThisYear"));
        assertThat(given.total().spentCount()).isEqualTo(1);
    }

    private long category(String name) {
        Long id = jdbc.queryForObject("SELECT id FROM category WHERE name = ?", Long.class, name);
        return id == null ? -1 : id;
    }

    private static String text(JsonNode node, String field) {
        return node.get(field).stringValue();
    }
}
