package com.finalysis.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.receipt.ReceiptService;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.ReceiptFiles;
import com.finalysis.tax.TaxMarkService;
import com.finalysis.tax.TaxType;
import com.finalysis.vault.VaultFakes.FakeDatabaseRuntime;
import com.finalysis.vault.VaultFakes.FakeVaultMount;
import com.finalysis.vault.VaultFakes.VaultEvents;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receipts with the vault on (docs/plans/phase-10.md §20; ACC-03): a file is stored inside the vault's receipts
 * folder under a generated name, owner-only, as its cleaned bytes; its kind comes from its content whatever the
 * upload says; it is served as an attachment with a fixed type; deleting it deletes the file, and so does deleting
 * its statement; nothing is read or written while locked; a full vault and an eleventh receipt are refused; the
 * year's ZIP holds the CSV and the marked transactions' receipts. Generated files only ({@link ReceiptFiles}).
 */
@VaultEnabledTest
class ReceiptsTest {

    private static final String PASSWORD = "receipts test password";
    private static final String OFX = "ofx/northfield-checking_2026-04.ofx";
    private static final String CLIENT_NAME = "IMG_4471 acct-0047391001.jpg";

    private final MockMvc mvc;
    private final JsonMapper json;
    private final VaultService vault;
    private final VaultProperties properties;
    private final FakeVaultMount mount;
    private final FakeDatabaseRuntime runtime;
    private final VaultEvents events;
    private final AccountRepository accounts;
    private final JdbcTemplate jdbc;
    private final ReceiptService receipts;
    private final TaxMarkService marks;
    private ImportTestSupport support;
    private long statementId;
    private long txn;
    private long otherTxn;

    ReceiptsTest(MockMvc mvc, JsonMapper json, VaultService vault, VaultProperties properties, FakeVaultMount mount,
                 FakeDatabaseRuntime runtime, VaultEvents events, AccountRepository accounts, JdbcTemplate jdbc,
                 ReceiptService receipts, TaxMarkService marks) {
        this.mvc = mvc;
        this.json = json;
        this.vault = vault;
        this.properties = properties;
        this.mount = mount;
        this.runtime = runtime;
        this.events = events;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.receipts = receipts;
        this.marks = marks;
    }

    @BeforeEach
    void unlockedVaultWithAStatement() throws Exception {
        VaultTestState.reset(vault, properties, mount, runtime, events);
        vault.setup(PASSWORD);
        support = new ImportTestSupport(mvc, accounts, jdbc);
        long account = support.account(AccountType.CHECKING, "1001");
        MockHttpServletResponse imported = support.upload(account, "april.ofx", ImportTestSupport.sample(OFX))
                .andReturn().getResponse();
        assertThat(imported.getStatus()).isEqualTo(201);
        statementId = json.readTree(imported.getContentAsString()).get("statementId").asLong();
        List<Long> ids = jdbc.queryForList("SELECT id FROM txn WHERE statement_id = ? AND NOT is_transfer "
                + "AND amount < 0 ORDER BY txn_date, id LIMIT 2", Long.class, statementId);
        txn = ids.get(0);
        otherTxn = ids.get(1);
    }

    @AfterEach
    void cleanUp() {
        receipts.useFreeBytes(() -> Long.MAX_VALUE / 2);
        if (vault.state() != VaultState.UNLOCKED) {
            vault.unlock(PASSWORD);
        }
        support.deleteCreatedAccounts();
        VaultTestSupport.deleteRecursively(receiptsDir());
    }

    // ------------------------------------------------------------------ helpers

    private Path receiptsDir() {
        return properties.mountPoint().resolve("receipts");
    }

    private List<Path> files() throws Exception {
        if (!Files.isDirectory(receiptsDir())) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(receiptsDir())) {
            return files.sorted().toList();
        }
    }

    private MockHttpServletResponse attach(long txnId, String name, String claimedType, byte[] bytes)
            throws Exception {
        return mvc.perform(multipart("/api/transactions/{id}/receipts", txnId)
                .file(new MockMultipartFile("file", name, claimedType, bytes))).andReturn().getResponse();
    }

    private JsonNode attached(long txnId, String name, byte[] bytes) throws Exception {
        MockHttpServletResponse response = attach(txnId, name, "application/octet-stream", bytes);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString());
    }

    private JsonNode list(long txnId) throws Exception {
        return json.readTree(mvc.perform(get("/api/transactions/{id}/receipts", txnId)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private String problemType(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).get("type").asString();
    }

    // ------------------------------------------------------------------ storing

    @Test
    void aReceiptIsStoredInTheVaultUnderAGeneratedNameOwnerOnlyAsItsCleanedBytes() throws Exception {
        JsonNode receipt = attached(txn, CLIENT_NAME, ReceiptFiles.phoneJpeg());

        assertThat(receipt.get("name").asString()).as("the original name is metadata").isEqualTo(CLIENT_NAME);
        assertThat(receipt.get("kind").asString()).isEqualTo("JPEG");
        assertThat(receipt.get("shownInline").asBoolean()).isTrue();
        assertThat(receipt.get("txnId").asLong()).isEqualTo(txn);
        assertThat(receipt.has("storedName")).as("the stored name never leaves").isFalse();
        List<Path> files = files();
        assertThat(files).hasSize(1);
        Path file = files.getFirst();
        assertThat(file.getParent()).as("inside the vault's mount").isEqualTo(receiptsDir());
        assertThat(file.getFileName().toString()).matches("[0-9a-f]{32}\\.jpg")
                .doesNotContain("IMG").doesNotContain("0047391001");
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        byte[] stored = Files.readAllBytes(file);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).as("the embedded metadata is not on disk")
                .doesNotContain(ReceiptFiles.CANARY).doesNotContain("xmpmeta");
        assertThat(ReceiptFiles.pixels(stored)).isEqualTo(ReceiptFiles.pixels(ReceiptFiles.plainJpeg()));
        assertThat(receipt.get("sizeBytes").asLong()).isEqualTo(stored.length);
        assertThat(jdbc.queryForObject("SELECT stored_name || '|' || original_name || '|' || size_bytes "
                + "FROM txn_receipt WHERE txn_id = ?", String.class, txn))
                .isEqualTo(file.getFileName() + "|" + CLIENT_NAME + "|" + stored.length);

        assertThat(json.readTree(mvc.perform(get("/api/transactions/{id}", txn)).andReturn().getResponse()
                .getContentAsString()).get("receiptCount").asInt()).isEqualTo(1);
        assertThat(list(txn)).hasSize(1);
        assertThat(list(otherTxn)).isEmpty();
    }

    @Test
    void theKindComesFromTheContentWhateverTheNameAndTheBrowserSay() throws Exception {
        MockHttpServletResponse png = attach(txn, "receipt.pdf", "application/pdf", ReceiptFiles.annotatedPng());
        assertThat(png.getStatus()).isEqualTo(201);
        assertThat(json.readTree(png.getContentAsString()).get("kind").asString()).isEqualTo("PNG");
        assertThat(attached(txn, "scan.jpg", ReceiptFiles.pdf()).get("kind").asString()).isEqualTo("PDF");
        assertThat(attached(txn, "../../etc/passwd", ReceiptFiles.heic()).get("name").asString())
                .as("a path in the name is cut off, and never used").isEqualTo("passwd");
        assertThat(files()).extracting(f -> f.getFileName().toString().replaceAll("^[0-9a-f]{32}", ""))
                .containsExactlyInAnyOrder(".png", ".pdf", ".heic");
        assertThat(files()).allSatisfy(f -> assertThat(f.getParent()).isEqualTo(receiptsDir()));

        Map<String, byte[]> refused = new LinkedHashMap<>();
        refused.put("page.jpg", "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8));
        refused.put("vector.png", "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8));
        refused.put("archive.pdf", new byte[] {'P', 'K', 3, 4, 20, 0, 0, 0});
        refused.put("notes.jpg", "Lunch 12.50".getBytes(StandardCharsets.UTF_8));
        refused.put("empty.jpg", new byte[0]);
        for (Map.Entry<String, byte[]> file : refused.entrySet()) {
            MockHttpServletResponse response = attach(txn, file.getKey(), "image/jpeg", file.getValue());
            assertThat(response.getStatus()).as(file.getKey()).isEqualTo(415);
            assertThat(problemType(response)).isEqualTo("urn:finalysis:problem:unsupported-receipt");
            assertThat(response.getContentAsString()).as("the refusal never quotes the file or its name")
                    .doesNotContain(file.getKey()).doesNotContain("alert");
        }
        assertThat(files()).as("nothing refused was stored").hasSize(3);
        assertThat(attach(987_654_321L, "a.jpg", "image/jpeg", ReceiptFiles.plainJpeg()).getStatus()).isEqualTo(404);
    }

    // ------------------------------------------------------------------ serving and deleting

    @Test
    void aReceiptIsServedAsAnAttachmentWithAFixedTypeAndOnlyThroughItsOwnTransaction() throws Exception {
        long jpeg = attached(txn, CLIENT_NAME, ReceiptFiles.phoneJpeg()).get("id").asLong();
        long pdf = attached(txn, "invoice.html", ReceiptFiles.pdf()).get("id").asLong();

        MockHttpServletResponse image = mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, jpeg))
                .andReturn().getResponse();
        assertThat(image.getStatus()).isEqualTo(200);
        assertThat(image.getContentType()).isEqualTo("image/jpeg");
        assertThat(image.getHeader("Content-Disposition")).as("a generated name, never the uploaded one")
                .isEqualTo("attachment; filename=\"receipt-" + jpeg + ".jpg\"");
        assertThat(image.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(image.getHeader("Content-Security-Policy")).isEqualTo("default-src 'none'; sandbox");
        assertThat(image.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(image.getContentAsByteArray()).isEqualTo(Files.readAllBytes(files().stream()
                .filter(f -> f.toString().endsWith(".jpg")).findFirst().orElseThrow()));

        MockHttpServletResponse document = mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, pdf))
                .andReturn().getResponse();
        assertThat(document.getContentType()).as("from the stored kind, not the name it came with")
                .isEqualTo("application/pdf");
        assertThat(document.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"receipt-" + pdf + ".pdf\"");

        assertThat(mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", otherTxn, jpeg)).andReturn()
                .getResponse().getStatus()).as("another transaction's path").isEqualTo(404);
        assertThat(mvc.perform(delete("/api/transactions/{t}/receipts/{r}", otherTxn, jpeg)).andReturn()
                .getResponse().getStatus()).isEqualTo(404);
        assertThat(files()).hasSize(2);
    }

    @Test
    void deletingAReceiptDeletesItsFileAndDeletingTheStatementDeletesTheRest() throws Exception {
        long first = attached(txn, "a.jpg", ReceiptFiles.plainJpeg()).get("id").asLong();
        attached(txn, "b.png", ReceiptFiles.plainPng());
        attached(otherTxn, "c.pdf", ReceiptFiles.pdf());
        Path stray = Files.writeString(receiptsDir().resolve("notes-of-mine.txt"), "not a receipt");
        assertThat(files()).hasSize(4);

        assertThat(mvc.perform(delete("/api/transactions/{t}/receipts/{r}", txn, first)).andReturn().getResponse()
                .getStatus()).isEqualTo(204);

        assertThat(files()).hasSize(3).noneMatch(f -> f.toString().endsWith(".jpg"));
        assertThat(list(txn)).hasSize(1);
        assertThat(mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, first)).andReturn().getResponse()
                .getStatus()).isEqualTo(404);

        // the statement goes: asked first, since receipts would be lost; then its txns, their rows and the files
        MockHttpServletResponse asked = mvc.perform(delete("/api/statements/{id}", statementId)).andReturn()
                .getResponse();
        assertThat(asked.getStatus()).isEqualTo(409);
        assertThat(problemType(asked)).isEqualTo("urn:finalysis:problem:confirmation-required");
        assertThat(json.readTree(asked.getContentAsString()).get("receipts").asInt()).isEqualTo(2);
        assertThat(files()).as("nothing was deleted").hasSize(3);

        assertThat(mvc.perform(delete("/api/statements/{id}", statementId).param("confirmLoss", "true")).andReturn()
                .getResponse().getStatus()).isEqualTo(200);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt", Integer.class)).isZero();
        assertThat(files()).as("every receipt file is gone; a file that isn't a receipt is not this code's")
                .containsExactly(stray);
    }

    @Test
    void theSweepRemovesAFileWithoutARowAndAnInterruptedUploadAndKeepsEveryNamedFile() throws Exception {
        attached(txn, "a.jpg", ReceiptFiles.plainJpeg());
        Path named = files().getFirst();
        Path orphan = Files.write(receiptsDir().resolve("0123456789abcdef0123456789abcdef.png"),
                ReceiptFiles.plainPng());
        Path interrupted = Files.write(receiptsDir().resolve(".fedcba9876543210fedcba9876543210.jpg.tmp"),
                new byte[] {1});

        vault.lock("test");
        vault.unlock(PASSWORD); // the sweep runs each time the vault opens

        assertThat(files()).containsExactly(named);
        assertThat(orphan).doesNotExist();
        assertThat(interrupted).doesNotExist();
    }

    // ------------------------------------------------------------------ limits and gates

    @Test
    void anEleventhReceiptAndAFileOverTenMegabytesAreRefused() throws Exception {
        byte[] png = ReceiptFiles.plainPng();
        for (int i = 0; i < ReceiptService.MAX_PER_TXN; i++) {
            attached(txn, "r" + i + ".png", png);
        }

        MockHttpServletResponse eleventh = attach(txn, "r10.png", "image/png", png);

        assertThat(eleventh.getStatus()).isEqualTo(409);
        assertThat(problemType(eleventh)).isEqualTo("urn:finalysis:problem:too-many-receipts");
        assertThat(files()).hasSize(10);
        assertThat(attached(otherTxn, "other.png", png).get("kind").asString()).as("the limit is per transaction")
                .isEqualTo("PNG");

        byte[] large = new byte[(int) ReceiptService.MAX_BYTES + 1];
        System.arraycopy(ReceiptFiles.pdf(), 0, large, 0, ReceiptFiles.pdf().length);
        MockHttpServletResponse tooLarge = attach(otherTxn, "large.pdf", "application/pdf", large);
        assertThat(tooLarge.getStatus()).isEqualTo(413);
        assertThat(problemType(tooLarge)).isEqualTo("urn:finalysis:problem:payload-too-large");
        assertThat(files()).hasSize(11);
    }

    @Test
    void anUploadThatWouldNotFitIsRefusedWithWhatIsFreeAndSettingsSeesTheSpace() throws Exception {
        JsonNode storage = json.readTree(mvc.perform(get("/api/receipts/storage")).andReturn().getResponse()
                .getContentAsString());
        assertThat(storage.get("vault").asBoolean()).isTrue();
        assertThat(storage.get("totalBytes").asLong()).isPositive()
                .isEqualTo(storage.get("usedBytes").asLong() + storage.get("freeBytes").asLong());
        assertThat(storage.get("free").asString()).matches("[0-9.]+ (bytes|KB|MB|GB|TB)");
        assertThat(storage.get("receiptCount").asInt()).isZero();
        assertThat(storage.get("receipts").asString()).isEqualTo("0 bytes");

        receipts.useFreeBytes(() -> 70L * 1024 * 1024); // 70 MB free, 64 MB of it kept for the database
        byte[] sixAndAHalf = new byte[6 * 1024 * 1024 + 512 * 1024];
        System.arraycopy(ReceiptFiles.pdf(), 0, sixAndAHalf, 0, 9);
        byte[] end = "\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(end, 0, sixAndAHalf, sixAndAHalf.length - end.length, end.length);

        MockHttpServletResponse full = attach(txn, "big.pdf", "application/pdf", sixAndAHalf);

        assertThat(full.getStatus()).isEqualTo(507);
        assertThat(problemType(full)).isEqualTo("urn:finalysis:problem:vault-full");
        assertThat(json.readTree(full.getContentAsString()).get("detail").asString())
                .contains("6.5 MB").contains("70.0 MB are free").contains("64.0 MB are kept for the database")
                .contains("Nothing was stored");
        assertThat(files()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt", Integer.class)).isZero();

        JsonNode small = attached(txn, "small.png", ReceiptFiles.plainPng());
        JsonNode after = json.readTree(mvc.perform(get("/api/receipts/storage")).andReturn().getResponse()
                .getContentAsString());
        assertThat(after.get("receiptCount").asInt()).isEqualTo(1);
        assertThat(after.get("receiptsBytes").asLong()).isEqualTo(small.get("sizeBytes").asLong());
    }

    @Test
    void whileLockedNothingIsReadWrittenOrListed() throws Exception {
        long id = attached(txn, "a.jpg", ReceiptFiles.plainJpeg()).get("id").asLong();
        vault.lock("test");

        assertThat(attach(txn, "b.jpg", "image/jpeg", ReceiptFiles.plainJpeg()).getStatus()).isEqualTo(423);
        assertThat(mvc.perform(get("/api/transactions/{t}/receipts", txn)).andReturn().getResponse().getStatus())
                .isEqualTo(423);
        MockHttpServletResponse file = mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, id))
                .andReturn().getResponse();
        assertThat(file.getStatus()).isEqualTo(423);
        assertThat(file.getContentAsByteArray().length).as("no byte of the file").isLessThan(1000);
        assertThat(mvc.perform(delete("/api/transactions/{t}/receipts/{r}", txn, id)).andReturn().getResponse()
                .getStatus()).isEqualTo(423);
        assertThat(mvc.perform(get("/api/receipts/storage")).andReturn().getResponse().getStatus()).isEqualTo(423);
        assertThat(mvc.perform(get("/api/tax/export").param("year", "2026").param("format", "zip")).andReturn()
                .getResponse().getStatus()).isEqualTo(423);
    }

    // ------------------------------------------------------------------ the export's ZIP

    @Test
    void theYearsZipHoldsTheCsvWithAReceiptsColumnAndTheMarkedTransactionsReceiptsNamedByDateMerchantAndAmount()
            throws Exception {
        marks.mark(txn, TaxType.MEDICAL, null);
        attached(txn, "one.jpg", ReceiptFiles.phoneJpeg());
        attached(txn, "two.pdf", ReceiptFiles.pdf());
        attached(otherTxn, "unmarked.png", ReceiptFiles.plainPng()); // its transaction is not marked: not exported
        Map<String, Object> row = jdbc.queryForMap("SELECT txn_date::text AS d, coalesce(merchant, raw_description) "
                + "AS m, abs(amount)::text AS a FROM txn WHERE id = ?", txn);
        String stem = row.get("d") + "_" + String.valueOf(row.get("m")).toUpperCase().replaceAll("[^A-Z0-9]+", "-")
                .replaceAll("^-+|-+$", "") + "_" + row.get("a");

        MockHttpServletResponse response = mvc.perform(get("/api/tax/export").param("year", "2026")
                .param("format", "zip")).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/zip");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"tax-deductible-2026.zip\"");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        assertThat(new ArrayList<>(entries.keySet())).containsExactly("tax-deductible-2026.csv",
                "receipts/" + stem + ".jpg", "receipts/" + stem + "_2.pdf");
        String csv = new String(entries.get("tax-deductible-2026.csv"), StandardCharsets.UTF_8);
        assertThat(csv.lines().findFirst().orElseThrow())
                .isEqualTo("Date,Merchant,Amount,Account,Type,Note,Statement,Receipts");
        assertThat(csv.lines().skip(1).findFirst().orElseThrow()).endsWith("," + stem + ".jpg; " + stem + "_2.pdf");
        assertThat(entries.get("receipts/" + stem + "_2.pdf")).isEqualTo(ReceiptFiles.pdf());
        assertThat(new String(entries.get("receipts/" + stem + ".jpg"), StandardCharsets.ISO_8859_1))
                .as("what is exported is what is stored: no embedded metadata").doesNotContain(ReceiptFiles.CANARY);

        MockHttpServletResponse plain = mvc.perform(get("/api/tax/export").param("year", "2026")).andReturn()
                .getResponse();
        assertThat(plain.getContentAsString().lines().findFirst().orElseThrow())
                .as("the plain CSV is what it was").isEqualTo("Date,Merchant,Amount,Account,Type,Note,Statement");
        assertThat(mvc.perform(get("/api/tax/export").param("year", "2026").param("format", "tar")).andReturn()
                .getResponse().getStatus()).isEqualTo(400);
    }
}
