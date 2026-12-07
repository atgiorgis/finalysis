package com.finalysis;

import com.finalysis.support.BuildLevels;
import org.junit.jupiter.api.Tag;
import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.account.AccountRepository;
import com.finalysis.ai.outbound.OutboundPayloadGuard;
import com.finalysis.ai.outbound.RedactionContext;
import com.finalysis.ai.outbound.RedactionContextQuery;
import com.finalysis.ai.outbound.Redactor;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.IntegrationTest;
import com.finalysis.support.SampleEdition2;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * Edition 2 of the sample data (docs/plans/phase-10.md §14) imported for real, through the API, as the loader does:
 * every statement of ten years reconciles, every row of the generator's answer key is found, transfer detection links
 * exactly the key's transfers, and every merchant either passes redaction and the outbound guard or is one the
 * generator withholds on purpose (a payment to a person). No model is called.
 */
@IntegrationTest
@AutoConfigureMockMvc
@Tag(BuildLevels.SLOW)
class SampleEdition2ImportTest {

    private final ImportTestSupport support;
    private final SampleDataImport sample;
    private final JdbcTemplate jdbc;
    private final Redactor redactor;
    private final OutboundPayloadGuard guard;
    private final RedactionContextQuery contextQuery;

    SampleEdition2ImportTest(MockMvc mockMvc, AccountRepository accounts, JdbcTemplate jdbc, JsonMapper jsonMapper,
                             Redactor redactor, OutboundPayloadGuard guard, RedactionContextQuery contextQuery) {
        this.support = new ImportTestSupport(mockMvc, accounts, jdbc);
        this.sample = SampleEdition2.importer(support, jsonMapper);
        this.jdbc = jdbc;
        this.redactor = redactor;
        this.guard = guard;
        this.contextQuery = contextQuery;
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
    void tenYearsImportReconcileAndPassRedaction() throws Exception {
        List<String[]> key = SampleEdition2.answerKey();
        long start = System.nanoTime();
        Map<String, Long> accounts = sample.load();
        long importMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(accounts).hasSize(6);
        assertThat(support.count("SELECT count(*) FROM txn")).isEqualTo(key.size());
        assertThat(support.count("SELECT count(*) FROM statement")).isEqualTo(SampleEdition2.manifest().size());
        assertThat(support.count("SELECT count(*) FROM statement WHERE balance_check <> 'PASSED'"))
                .as("every statement's balances check out").isZero();
        assertThat(support.count("SELECT count(*) FROM unparsed_upload")).isZero();
        assertThat(jdbc.queryForList("""
                SELECT txn_date || ' ' || raw_description || ' ' || amount FROM txn
                WHERE NOT is_transfer AND (raw_description LIKE 'ONLINE TRANSFER%' OR raw_description LIKE '%THANK YOU%'
                                           OR raw_description LIKE '%AUTOPAY' AND raw_description LIKE 'APEX%'
                                           OR raw_description LIKE '%CARD ONLINE PMT')
                """, String.class)).as("no transfer of the key is left unlinked").isEmpty();
        assertThat(support.count("SELECT count(*) FROM txn WHERE is_transfer"))
                .as("detection links exactly the key's transfers")
                .isEqualTo((int) key.stream().filter(c -> c[6].equals("true")).count());

        // Redaction, on the merchants as the rules left them (before the key's categories are applied).
        RedactionContext context = contextQuery.load();
        List<String> held = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        jdbc.query("SELECT DISTINCT merchant, counterparty, raw_description FROM txn WHERE NOT is_transfer", rs -> {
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
        assertThat(new TreeSet<>(held)).as("withheld on purpose: payments to a person, and only those")
                .containsExactlyElementsOf(new TreeSet<>(SampleEdition2.withheld()));

        // The generator's key names every imported row.
        sample.applyAnswerKey(jdbc, accounts);
        int merchants = support.count("SELECT count(DISTINCT merchant) FROM txn WHERE NOT is_transfer");
        assertThat(merchants).as("about 200 merchants as the app cleans them").isBetween(150, 250);
        System.out.printf("Edition 2: %d transactions in %d statements imported in %d ms; %d merchants%n", key.size(),
                SampleEdition2.manifest().size(), importMillis, merchants);
    }
}
