package com.finalysis.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.finalysis.account.AccountRepository;
import com.finalysis.account.AccountType;
import com.finalysis.receipt.ReceiptService;
import com.finalysis.receipt.ReceiptTextReader.Failed;
import com.finalysis.receipt.ReceiptTextReader.NoText;
import com.finalysis.receipt.ReceiptTextReason;
import com.finalysis.receipt.ReceiptTextService;
import com.finalysis.support.ImportTestSupport;
import com.finalysis.support.ReceiptFiles;
import com.finalysis.support.StandInReceiptReader;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receipt text around the reading (docs/plans/phase-10.md §25; ACC-03), with a stand-in reader on every platform:
 * attaching never waits; the reader gets the receipt's generated path and nothing of the user's; each state and its
 * sentence; nothing is retried by itself and a failure is retried when asked; the receipts from before are queued
 * when the vault opens, one at a time; a lock part-way leaves the receipt pending; a HEIC gets a cleaned JPEG
 * preview beside it; the text is in one response, no list, no export and no log line. Generated files only.
 */
@VaultEnabledTest
@ExtendWith(OutputCaptureExtension.class)
class ReceiptTextTest {

    private static final String PASSWORD = "receipt text test password";
    private static final String OFX = "ofx/northfield-checking_2026-04.ofx";
    private static final String HOSTILE_NAME = "IMG_4471 $(whoami); rm -rf ~ `id` -e acct-0047391001.jpg";
    private static final String[] LINES = {"CORNER MARKET 0412", "OAT MILK 1L", "TOTAL 25.74"};
    private static final String TEXT = String.join("\n", LINES);
    private static final Duration WAIT = Duration.ofSeconds(20);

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
    private final ReceiptTextService texts;
    private final TaxMarkService marks;
    private final StandInReceiptReader reader = new StandInReceiptReader().lines(LINES);
    private final StandInReceiptReader noReader = new StandInReceiptReader().available(false);
    private ImportTestSupport support;
    private long statementId;
    private long txn;
    private long otherTxn;

    ReceiptTextTest(MockMvc mvc, JsonMapper json, VaultService vault, VaultProperties properties,
                    FakeVaultMount mount, FakeDatabaseRuntime runtime, VaultEvents events, AccountRepository accounts,
                    JdbcTemplate jdbc, ReceiptService receipts, ReceiptTextService texts, TaxMarkService marks) {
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
        this.texts = texts;
        this.marks = marks;
    }

    @BeforeEach
    void unlockedVaultWithAStatementAndAStandInReader() throws Exception {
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
        texts.use(reader, reader);
    }

    @AfterEach
    void cleanUp() throws Exception {
        reader.release();
        receipts.useFreeBytes(() -> Long.MAX_VALUE / 2);
        if (vault.state() != VaultState.UNLOCKED) {
            vault.unlock(PASSWORD);
        }
        await("the queue to empty", texts::idle);
        texts.use(noReader, noReader); // as the other test classes of this context expect: nothing is read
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

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!done.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waiting for " + what).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private JsonNode attach(long txnId, String name, byte[] bytes) throws Exception {
        MockHttpServletResponse response = mvc.perform(multipart("/api/transactions/{id}/receipts", txnId)
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes))).andReturn()
                .getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString());
    }

    /** Attaches and waits until the queue is done with it. */
    private long attachAndRead(long txnId, String name, byte[] bytes) throws Exception {
        long id = attach(txnId, name, bytes).get("id").asLong();
        await("receipt " + id + " to leave the queue", () -> !"PENDING".equals(state(id)));
        return id;
    }

    private String state(long receiptId) {
        return jdbc.queryForList("SELECT state FROM txn_receipt_text WHERE receipt_id = ?", String.class, receiptId)
                .stream().findFirst().orElse(null);
    }

    private Map<String, Object> row(long receiptId) {
        return jdbc.queryForMap("SELECT * FROM txn_receipt_text WHERE receipt_id = ?", receiptId);
    }

    private String listBody(long txnId) throws Exception {
        return mvc.perform(get("/api/transactions/{id}/receipts", txnId)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode listed(long txnId, long receiptId) throws Exception {
        for (JsonNode receipt : json.readTree(listBody(txnId))) {
            if (receipt.get("id").asLong() == receiptId) {
                return receipt;
            }
        }
        throw new AssertionError("receipt " + receiptId + " is not listed");
    }

    private MockHttpServletResponse textOf(long txnId, long receiptId) throws Exception {
        return mvc.perform(get("/api/transactions/{t}/receipts/{r}/text", txnId, receiptId)).andReturn()
                .getResponse();
    }

    private JsonNode retry(long txnId, long receiptId) throws Exception {
        MockHttpServletResponse response = mvc.perform(post("/api/transactions/{t}/receipts/{r}/text/retry", txnId,
                receiptId)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return json.readTree(response.getContentAsString());
    }

    /** Receipts as they were before this step: stored, with no row in the text table. */
    private List<Long> attachedBeforeThisStep(int count) throws Exception {
        texts.use(noReader, noReader);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(attach(i % 2 == 0 ? txn : otherTxn, "old-" + i + ".png", ReceiptFiles.plainPng()).get("id")
                    .asLong());
        }
        jdbc.update("DELETE FROM txn_receipt_text");
        texts.use(reader, reader);
        return ids;
    }

    // ------------------------------------------------------------------ A. reading

    @Test
    void attachingAnswersWhileTheReadingIsStillRunningAndTheTextArrivesAfterwards() throws Exception {
        reader.hold();

        JsonNode receipt = attach(txn, "a.jpg", ReceiptFiles.plainJpeg());

        long id = receipt.get("id").asLong();
        assertThat(receipt.get("textState").asString()).as("the answer did not wait for the reader")
                .isEqualTo("PENDING");
        assertThat(receipt.get("textNote").isNull()).isTrue();
        assertThat(receipt.get("textRetryable").asBoolean()).isFalse();
        assertThat(reader.awaitEntered(WAIT)).as("the reading started in the background").isTrue();
        assertThat(state(id)).isEqualTo("PENDING");
        JsonNode waiting = json.readTree(textOf(txn, id).getContentAsString());
        assertThat(waiting.get("state").asString()).isEqualTo("PENDING");
        assertThat(waiting.get("text").isNull()).isTrue();

        reader.release();
        await("the text", () -> "READ".equals(state(id)));

        Map<String, Object> row = row(id);
        assertThat(row.get("text")).isEqualTo(TEXT);
        assertThat(row.get("reader")).as("by what").isEqualTo(StandInReceiptReader.NAME);
        assertThat(row.get("read_at")).as("when").isNotNull();
        assertThat(row.get("reason")).isNull();
        assertThat(row.get("attempts")).isEqualTo(1);
        JsonNode listed = listed(txn, id);
        assertThat(listed.get("textState").asString()).isEqualTo("READ");
        assertThat(listed.get("textReader").asString()).isEqualTo(StandInReceiptReader.NAME);
        assertThat(listed.get("textReadAt").asString()).isNotBlank();
        MockHttpServletResponse text = textOf(txn, id);
        assertThat(text.getStatus()).isEqualTo(200);
        assertThat(text.getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode body = json.readTree(text.getContentAsString());
        assertThat(body.get("text").asString()).isEqualTo(TEXT);
        assertThat(body.get("state").asString()).isEqualTo("READ");
        assertThat(body.get("reader").asString()).isEqualTo(StandInReceiptReader.NAME);
        assertThat(textOf(otherTxn, id).getStatus()).as("only through its own transaction").isEqualTo(404);
    }

    @Test
    void theReaderGetsTheGeneratedPathInsideTheVaultAndNothingOfTheUsersFileName() throws Exception {
        long id = attachAndRead(txn, HOSTILE_NAME, ReceiptFiles.phoneJpeg());

        assertThat(listed(txn, id).get("name").asString()).as("the name is kept, as metadata").contains("IMG_4471");
        assertThat(reader.read).hasSize(1);
        Path given = reader.read.getFirst();
        assertThat(given.isAbsolute()).isTrue();
        assertThat(given.getParent()).isEqualTo(receiptsDir());
        assertThat(given.getFileName().toString()).matches("[0-9a-f]{32}\\.jpg");
        assertThat(given.toString()).doesNotContain("IMG").doesNotContain("whoami").doesNotContain("0047391001")
                .doesNotContain(" ").doesNotContain("$").doesNotContain(";").doesNotContain("`");
        assertThat(given).isEqualTo(files().getFirst());
    }

    @Test
    void aPdfIsLeftUnreadAndSaysSoAndWithoutAReaderAnImageSaysItNeedsAMac() throws Exception {
        long pdf = attachAndRead(txn, "invoice.pdf", ReceiptFiles.pdf());

        assertThat(reader.read).as("a PDF never reaches the reader").isEmpty();
        JsonNode listed = listed(txn, pdf);
        assertThat(listed.get("textState").asString()).isEqualTo("NOT_READ");
        assertThat(listed.get("textNote").asString()).isEqualTo(ReceiptTextReason.PDF.sentence())
                .isEqualTo("PDF receipts aren't read yet; only images are.");
        assertThat(listed.get("textRetryable").asBoolean()).isFalse();
        assertThat(row(pdf).get("reason")).isEqualTo("PDF");
        assertThat(retry(txn, pdf).get("textState").asString())
                .as("asking again changes nothing for a PDF").isEqualTo("NOT_READ");

        texts.use(noReader, noReader);
        long image = attach(txn, "a.png", ReceiptFiles.plainPng()).get("id").asLong();

        assertThat(state(image)).as("decided at once: there is nothing to wait for").isEqualTo("NOT_READ");
        assertThat(listed(txn, image).get("textNote").asString()).contains("needs a Mac");
        assertThat(noReader.read).isEmpty();

        // a reader appears (the vault is opened on a Mac): the image is read, the PDF still is not
        texts.use(reader, reader);
        vault.lock("test");
        vault.unlock(PASSWORD);
        await("the image to be read", () -> "READ".equals(state(image)));
        assertThat(state(pdf)).isEqualTo("NOT_READ");
        assertThat(reader.read).hasSize(1);
    }

    @Test
    void noTextIsFinalAndAFailureKeepsItsReasonUntilTheUserAsksAgain() throws Exception {
        reader.answering(path -> new NoText(StandInReceiptReader.NAME));
        long blank = attachAndRead(txn, "blank.png", ReceiptFiles.plainPng());

        assertThat(state(blank)).isEqualTo("NO_TEXT");
        assertThat(row(blank).get("text")).isNull();
        assertThat(row(blank).get("read_at")).isNotNull();
        JsonNode listed = listed(txn, blank);
        assertThat(listed.get("textRetryable").asBoolean()).isFalse();
        assertThat(listed.get("textNote").isNull()).isTrue();

        reader.answering(path -> new Failed(ReceiptTextReason.TIMED_OUT));
        long slow = attachAndRead(otherTxn, "slow.jpg", ReceiptFiles.plainJpeg());

        assertThat(state(slow)).isEqualTo("FAILED");
        assertThat(row(slow).get("reason")).isEqualTo("TIMED_OUT");
        assertThat(row(slow).get("read_at")).isNull();
        JsonNode failed = listed(otherTxn, slow);
        assertThat(failed.get("textNote").asString()).isEqualTo("Reading took too long and was stopped.");
        assertThat(failed.get("textRetryable").asBoolean()).isTrue();
        assertThat(reader.read).hasSize(2);

        // nothing is tried again by itself: not by another receipt's reading, not by a lock and unlock
        vault.lock("test");
        vault.unlock(PASSWORD);
        await("the queue", texts::idle);
        assertThat(reader.read).as("neither was read a second time").hasSize(2);
        assertThat(state(blank)).isEqualTo("NO_TEXT");
        assertThat(state(slow)).isEqualTo("FAILED");

        retry(txn, blank);
        await("the queue", texts::idle);
        assertThat(reader.read).as("a receipt without text is not read again when asked either").hasSize(2);

        reader.lines(LINES);
        assertThat(retry(otherTxn, slow).get("textState").asString()).isIn("PENDING", "READ");
        await("the second try", () -> "READ".equals(state(slow)));
        assertThat(row(slow).get("text")).isEqualTo(TEXT);
        assertThat(row(slow).get("reason")).isNull();
        assertThat(row(slow).get("attempts")).isEqualTo(2);
        assertThat(mvc.perform(post("/api/transactions/{t}/receipts/{r}/text/retry", txn, slow)).andReturn()
                .getResponse().getStatus()).as("only through its own transaction").isEqualTo(404);
    }

    @Test
    void aReaderThatThrowsAndAFileThatIsGoneAreFailuresAndTheQueueGoesOn() throws Exception {
        reader.answering(path -> {
            throw new IllegalStateException("the reader broke while holding " + TEXT);
        });
        long broken = attachAndRead(txn, "a.jpg", ReceiptFiles.plainJpeg());
        assertThat(state(broken)).isEqualTo("FAILED");
        assertThat(row(broken).get("reason")).isEqualTo("READER_FAILED");

        reader.lines(LINES);
        reader.hold();
        long gone = attach(otherTxn, "b.png", ReceiptFiles.plainPng()).get("id").asLong();
        assertThat(reader.awaitEntered(WAIT)).isTrue();
        reader.release();
        await("b", () -> "READ".equals(state(gone)));
        Files.delete(files().stream().filter(f -> f.toString().endsWith(".png")).findFirst().orElseThrow());
        jdbc.update("UPDATE txn_receipt_text SET state = 'FAILED', reason = 'TIMED_OUT', text = NULL, read_at = NULL "
                + "WHERE receipt_id = ?", gone);
        retry(otherTxn, gone);
        await("the retry", () -> "FAILED".equals(state(gone)));
        assertThat(row(gone).get("reason")).isEqualTo("FILE_MISSING");

        long after = attachAndRead(txn, "c.jpg", ReceiptFiles.plainJpeg());
        assertThat(state(after)).as("the queue went on").isEqualTo("READ");
    }

    @Test
    void receiptsFromBeforeThisStepAreReadWhenTheVaultOpensOneAtATimeAndOnlyOnce() throws Exception {
        List<Long> old = attachedBeforeThisStep(6);
        long pdf = attach(txn, "old.pdf", ReceiptFiles.pdf()).get("id").asLong();
        jdbc.update("DELETE FROM txn_receipt_text");
        assertThat(listed(txn, old.getFirst()).get("textState").asString())
                .as("a receipt nobody has looked at yet is waiting").isEqualTo("PENDING");

        vault.lock("test");
        vault.unlock(PASSWORD);
        await("the pass", () -> texts.idle() && jdbc.queryForObject(
                "SELECT count(*) FROM txn_receipt_text WHERE state = 'READ'", Integer.class) == 6);

        assertThat(reader.read).hasSize(6);
        assertThat(reader.mostAtOnce.get()).as("one at a time").isEqualTo(1);
        assertThat(state(pdf)).isEqualTo("NOT_READ");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_text", Integer.class))
                .as("every receipt has its row").isEqualTo(7);
        assertThat(jdbc.queryForList("SELECT DISTINCT text FROM txn_receipt_text WHERE state = 'READ'", String.class))
                .containsExactly(TEXT);

        vault.lock("test");
        vault.unlock(PASSWORD);
        await("the queue", texts::idle);
        assertThat(reader.read).as("the pass finds nothing the second time").hasSize(6);
    }

    @Test
    void aLockPartWayStopsTheReadingAndLeavesItPendingForTheNextUnlock() throws Exception {
        List<Long> old = attachedBeforeThisStep(3);
        reader.hold();
        vault.lock("test");
        vault.unlock(PASSWORD);
        assertThat(reader.awaitEntered(WAIT)).as("the first reading is in progress").isTrue();

        vault.lock("test");
        await("the reading to be interrupted", () -> reader.interrupted.get() == 1);
        reader.release();
        assertThat(reader.read).as("nothing more was started while locked").hasSize(1);
        assertThat(textOf(txn, old.getFirst()).getStatus()).isEqualTo(423);
        assertThat(mvc.perform(post("/api/transactions/{t}/receipts/{r}/text/retry", txn, old.getFirst()))
                .andReturn().getResponse().getStatus()).isEqualTo(423);

        vault.unlock(PASSWORD);
        await("the rest", () -> texts.idle() && jdbc.queryForObject(
                "SELECT count(*) FROM txn_receipt_text WHERE state = 'READ'", Integer.class) == 3);
        assertThat(reader.read).as("the interrupted one was read again, the others once").hasSize(4);
        assertThat(jdbc.queryForObject("SELECT max(attempts) FROM txn_receipt_text", Integer.class))
                .as("an interrupted reading is not an attempt").isEqualTo(1);
    }

    @Test
    void aReceiptAttachedDuringABacklogIsReadBeforeTheOlderOnes() throws Exception {
        List<Long> old = attachedBeforeThisStep(4);
        reader.hold();
        vault.lock("test");
        vault.unlock(PASSWORD);
        assertThat(reader.awaitEntered(WAIT)).isTrue();

        long fresh = attach(txn, "fresh.jpg", ReceiptFiles.plainJpeg()).get("id").asLong();
        reader.release();
        await("all five", () -> texts.idle() && jdbc.queryForObject(
                "SELECT count(*) FROM txn_receipt_text WHERE state = 'READ'", Integer.class) == 5);

        assertThat(reader.read).hasSize(5);
        assertThat(reader.read.get(1).getFileName().toString()).as("second: the new one, a JPEG")
                .endsWith(".jpg");
        assertThat(state(fresh)).isEqualTo("READ");
        assertThat(old).allMatch(id -> "READ".equals(state(id)));
    }

    @Test
    void deletingAReceiptOrItsStatementTakesTheTextWithIt() throws Exception {
        long first = attachAndRead(txn, "a.jpg", ReceiptFiles.plainJpeg());
        attachAndRead(otherTxn, "b.png", ReceiptFiles.plainPng());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_text", Integer.class)).isEqualTo(2);

        mvc.perform(delete("/api/transactions/{t}/receipts/{r}", txn, first));
        assertThat(state(first)).isNull();
        assertThat(textOf(txn, first).getStatus()).isEqualTo(404);

        assertThat(mvc.perform(delete("/api/statements/{id}", statementId).param("confirmLoss", "true")).andReturn()
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_text", Integer.class)).isZero();
    }

    /** Step 10-20 (docs/plans/phase-10.md §26.4): the lines a search matches are written with the text. */
    @Test
    void aReadReceiptsLinesAreStoredWithItsTextSoTheTransactionIsFoundByThem() throws Exception {
        long id = attachAndRead(txn, "a.jpg", ReceiptFiles.plainJpeg());
        reader.answering(path -> new NoText(StandInReceiptReader.NAME));
        long blank = attachAndRead(otherTxn, "blank.png", ReceiptFiles.plainPng());

        assertThat(jdbc.queryForList("SELECT line FROM txn_receipt_line WHERE receipt_id = ? ORDER BY line_no",
                String.class, id)).containsExactly(LINES);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_line WHERE receipt_id = ?", Integer.class,
                blank)).as("no text, no lines").isZero();

        JsonNode found = json.readTree(mvc.perform(get("/api/transactions").param("receiptWords", "oat mil"))
                .andReturn().getResponse().getContentAsString());
        assertThat(found.get("items")).hasSize(1);
        assertThat(found.get("items").get(0).get("id").asLong()).isEqualTo(txn);
        assertThat(found.get("items").get(0).get("receiptLine").asString()).isEqualTo("OAT MILK 1L");

        mvc.perform(delete("/api/transactions/{t}/receipts/{r}", txn, id));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM txn_receipt_line", Integer.class))
                .as("the lines go with the receipt").isZero();
        assertThat(json.readTree(mvc.perform(get("/api/transactions").param("receiptWords", "oat milk")).andReturn()
                .getResponse().getContentAsString()).get("items")).isEmpty();
    }

    // ------------------------------------------------------------------ B. the HEIC preview

    @Test
    void aHeicGetsACleanedJpegPreviewBesideItThatTheViewerIsServedAndThatGoesWithTheReceipt() throws Exception {
        reader.preview(ReceiptFiles.phoneJpeg());
        JsonNode attached = attach(txn, "IMG_0001.HEIC", ReceiptFiles.heic());
        long id = attached.get("id").asLong();
        await("the reading", () -> "READ".equals(state(id)));

        List<Path> files = files();
        assertThat(files).hasSize(2);
        Path heic = files.get(0);
        Path preview = files.get(1);
        assertThat(heic.getFileName().toString()).matches("[0-9a-f]{32}\\.heic");
        assertThat(preview.getFileName().toString()).isEqualTo(heic.getFileName() + ".preview.jpg");
        assertThat(reader.previewed).containsExactly(heic);
        assertThat(reader.read).as("the text is read from the HEIC itself").containsExactly(heic);
        assertThat(Files.getPosixFilePermissions(preview))
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        byte[] stored = Files.readAllBytes(preview);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).as("cleaned like any JPEG")
                .doesNotContain(ReceiptFiles.CANARY).doesNotContain("xmpmeta");
        assertThat(ReceiptFiles.pixels(stored)).isEqualTo(ReceiptFiles.pixels(ReceiptFiles.plainJpeg()));

        JsonNode listed = listed(txn, id);
        assertThat(listed.get("hasPreview").asBoolean()).isTrue();
        assertThat(listed.get("shownInline").asBoolean()).isTrue();
        assertThat(listed.get("kind").asString()).isEqualTo("HEIC");
        MockHttpServletResponse served = mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, id)
                .param("preview", "true")).andReturn().getResponse();
        assertThat(served.getStatus()).isEqualTo(200);
        assertThat(served.getContentType()).isEqualTo("image/jpeg");
        assertThat(served.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"receipt-" + id + "-preview.jpg\"");
        assertThat(served.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(served.getContentAsByteArray()).isEqualTo(stored);
        MockHttpServletResponse original = mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, id))
                .andReturn().getResponse();
        assertThat(original.getContentType()).as("the download is still the HEIC").isEqualTo("image/heic");
        assertThat(mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", otherTxn, id).param("preview", "true"))
                .andReturn().getResponse().getStatus()).isEqualTo(404);

        // the sweep keeps a preview whose receipt has a row, and removes one whose receipt is gone
        Path orphan = Files.write(receiptsDir().resolve("0123456789abcdef0123456789abcdef.heic.preview.jpg"),
                ReceiptFiles.plainJpeg());
        vault.lock("test");
        vault.unlock(PASSWORD);
        assertThat(files()).containsExactly(heic, preview);
        assertThat(orphan).doesNotExist();

        assertThat(mvc.perform(delete("/api/transactions/{t}/receipts/{r}", txn, id)).andReturn().getResponse()
                .getStatus()).isEqualTo(204);
        assertThat(files()).as("the receipt and its preview").isEmpty();
    }

    @Test
    void aJpegHasNoPreviewAndAHeicWhosePreviewCannotBeMadeOrDoesNotFitStaysADownload() throws Exception {
        reader.preview(ReceiptFiles.phoneJpeg());
        long jpeg = attachAndRead(txn, "a.jpg", ReceiptFiles.plainJpeg());
        assertThat(reader.previewed).isEmpty();
        assertThat(mvc.perform(get("/api/transactions/{t}/receipts/{r}/file", txn, jpeg).param("preview", "true"))
                .andReturn().getResponse().getStatus()).isEqualTo(404);

        reader.preview(null); // the conversion fails
        long first = attachAndRead(txn, "one.heic", ReceiptFiles.heic());
        reader.preview(ReceiptFiles.ascii("not a JPEG at all")); // the tool wrote something else
        long second = attachAndRead(txn, "two.heic", ReceiptFiles.heic());
        // a third, stored while nothing reads; by the time it is read the vault has no room for a preview
        texts.use(noReader, noReader);
        long third = attach(otherTxn, "three.heic", ReceiptFiles.heic()).get("id").asLong();
        receipts.useFreeBytes(() -> 0L);
        reader.preview(ReceiptFiles.phoneJpeg());
        texts.use(reader, reader);
        vault.lock("test");
        vault.unlock(PASSWORD);
        await("the third", () -> "READ".equals(state(third)));
        assertThat(reader.previewed).as("it was made, and not kept").hasSize(3);
        assertThat(listed(otherTxn, third).get("hasPreview").asBoolean()).isFalse();

        for (long id : List.of(first, second)) {
            assertThat(listed(txn, id).get("hasPreview").asBoolean()).isFalse();
            assertThat(listed(txn, id).get("shownInline").asBoolean()).isFalse();
            assertThat(state(id)).as("the text is read whatever became of the preview").isEqualTo("READ");
        }
        assertThat(files()).as("no preview file, and no temporary file left")
                .allMatch(f -> f.getFileName().toString().matches("[0-9a-f]{32}\\.(jpg|heic)(\\.preview\\.jpg)?"));
    }

    // ------------------------------------------------------------------ D. privacy

    @Test
    void theTextIsInOneResponseAndInNoListNoTransactionNoExportAndNoLogLine(CapturedOutput output)
            throws Exception {
        marks.mark(txn, TaxType.MEDICAL, null);
        long id = attachAndRead(txn, HOSTILE_NAME, ReceiptFiles.phoneJpeg());
        reader.answering(path -> new Failed(ReceiptTextReason.READER_FAILED));
        attachAndRead(txn, "failed.png", ReceiptFiles.plainPng());
        reader.answering(path -> {
            throw new IllegalStateException(TEXT);
        });
        attachAndRead(txn, "thrown.png", ReceiptFiles.plainPng());
        assertThat(json.readTree(textOf(txn, id).getContentAsString()).get("text").asString()).isEqualTo(TEXT);

        String list = listBody(txn);
        assertThat(list).contains("\"textState\":\"READ\"").doesNotContain("CORNER").doesNotContain("OAT MILK")
                .doesNotContain("\"text\":");
        for (String path : List.of("/api/transactions/" + txn, "/api/receipts/storage",
                "/api/tax/export?year=2026", "/api/transactions?from=2026-04-01&to=2026-04-30&page=0&size=50")) {
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .as(path).doesNotContain("CORNER").doesNotContain("OAT MILK");
        }
        MockHttpServletResponse zipped = mvc.perform(get("/api/tax/export").param("year", "2026")
                .param("format", "zip")).andReturn().getResponse();
        assertThat(zipped.getStatus()).isEqualTo(200);
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipped.getContentAsByteArray()))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                names.add(entry.getName());
                assertThat(new String(zip.readAllBytes(), StandardCharsets.ISO_8859_1)).as(entry.getName())
                        .doesNotContain("CORNER").doesNotContain("OAT MILK");
            }
        }
        assertThat(names).as("the CSV and the three files; no text file").hasSize(4)
                .noneMatch(name -> name.endsWith(".txt"));

        assertThat(output.getAll()).as("the readings were logged").contains("text read (3 lines")
                .contains("reading failed (READER_FAILED").contains("java.lang.IllegalStateException");
        assertThat(output.getAll()).as("and not a word of the text, the file's name or its path")
                .doesNotContain("CORNER").doesNotContain("OAT MILK").doesNotContain("25.74")
                .doesNotContain("IMG_4471").doesNotContain("whoami")
                .doesNotContain(files().getFirst().getFileName().toString());
    }
}
