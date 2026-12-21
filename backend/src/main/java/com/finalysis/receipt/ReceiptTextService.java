package com.finalysis.receipt;

import com.finalysis.api.NotFoundException;
import com.finalysis.receipt.ReceiptService.Located;
import com.finalysis.receipt.ReceiptTextReader.Failed;
import com.finalysis.receipt.ReceiptTextReader.NoText;
import com.finalysis.receipt.ReceiptTextReader.Reading;
import com.finalysis.receipt.ReceiptTextReader.Text;
import com.finalysis.vault.VaultLocking;
import com.finalysis.vault.VaultUnlocked;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Receipt text (docs/plans/phase-10.md §25; ACC-03): the text of a receipt image, read on this computer by
 * {@link ReceiptTextReader}, kept in {@code txn_receipt_text} beside the receipt. The only writer of that table.
 *
 * <p><b>The table is the queue.</b> A stored receipt gets a row: {@code PENDING} for an image when this computer has
 * a reader, {@code NOT_READ} with the reason otherwise (a PDF; no Mac). One background thread takes the pending rows
 * one at a time, newest receipt first, so a receipt attached now is not behind a backlog. Attaching never waits: it
 * writes the row and returns.
 *
 * <p><b>Every row ends.</b> A reading sets {@code READ}, {@code NO_TEXT} (final) or {@code FAILED} with a reason;
 * nothing is tried again by itself, and "Try again" in the UI puts a failed one back. Anything unexpected while
 * handling a row marks it failed too, so no row is picked up forever.
 *
 * <p><b>The pass over older receipts</b> is the same queue: each time the vault opens, every receipt without a row
 * gets one, and receipts once marked "needs a Mac" are queued again if there is a reader now.
 *
 * <p><b>The lines</b> of a read text are written with it, one row each, into {@code txn_receipt_line} (V32): what
 * receipt search matches against ({@link ReceiptSearch}; {@code receipt_matches()} for everyone else).
 *
 * <p><b>Locking</b> stops the thread and interrupts the reading in progress; the row stays {@code PENDING} and is
 * read after the next unlock.
 *
 * <p><b>The text is private to this class and its one endpoint.</b> It is never sent to a model or a server, is in
 * no tool result and no export, and is never logged: log lines here carry receipt ids, states, counts and
 * milliseconds. Chat and the MCP packages depend on nothing in this package ({@code ChatReadOnlyTest},
 * {@code PackageDependencyTest}).
 */
@Service
public class ReceiptTextService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ReceiptTextService.class);

    private final JdbcTemplate jdbc;
    private final ReceiptService receipts;
    private final ReceiptTextProperties properties;
    private volatile ReceiptTextReader reader;
    private volatile ReceiptPreviewMaker previews;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), runnable -> {
                Thread thread = new Thread(runnable, "receipt-text");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private volatile Thread running;
    /** Between {@link VaultUnlocked} and {@link VaultLocking}: the database and the files are there. */
    private volatile boolean open;

    ReceiptTextService(JdbcTemplate jdbc, ReceiptService receipts, ReceiptTextProperties properties,
                       ReceiptTextReader reader, ReceiptPreviewMaker previews) {
        this.jdbc = jdbc;
        this.receipts = receipts;
        this.properties = properties;
        this.reader = reader;
        this.previews = previews;
    }

    // ------------------------------------------------------------------ what the user sees

    /**
     * A receipt's text, read through its transaction.
     *
     * @throws NotFoundException for an unknown receipt of this txn
     */
    public ReceiptTextResponse text(long txnId, long receiptId) {
        ReceiptResponse receipt = receipts.get(txnId, receiptId);
        return jdbc.query("SELECT state, text, read_at, reader FROM txn_receipt_text WHERE receipt_id = ?",
                (rs, n) -> new ReceiptTextResponse(receiptId, ReceiptTextState.valueOf(rs.getString(1)),
                        rs.getString(2), rs.getObject(3, OffsetDateTime.class), rs.getString(4)), receiptId)
                .stream().findFirst()
                .orElseGet(() -> new ReceiptTextResponse(receiptId, receipt.textState(), null, null, null));
    }

    /**
     * Puts a failed reading back in the queue. A receipt in any other state is left as it is.
     *
     * @return the receipt as it now stands
     * @throws NotFoundException for an unknown receipt of this txn
     */
    public ReceiptResponse retry(long txnId, long receiptId) {
        receipts.get(txnId, receiptId);
        int queued = jdbc.update("""
                UPDATE txn_receipt_text SET state = 'PENDING', reason = NULL, queued_at = now()
                WHERE receipt_id = ? AND state = 'FAILED'""", receiptId);
        if (queued > 0) {
            log.info("Receipt {} is queued for another reading", receiptId);
            wake();
        }
        return receipts.get(txnId, receiptId);
    }

    // ------------------------------------------------------------------ the queue

    /** A receipt was just stored: its row, then the worker. Called while the attach is still answering. */
    @EventListener
    void onStored(ReceiptStored stored) {
        ReceiptTextReason reason = notReadReason(stored.kind());
        jdbc.update("""
                INSERT INTO txn_receipt_text (receipt_id, state, reason) VALUES (?, ?, ?)
                ON CONFLICT (receipt_id) DO NOTHING""", stored.receiptId(),
                (reason == null ? ReceiptTextState.PENDING : ReceiptTextState.NOT_READ).name(),
                reason == null ? null : reason.name());
        if (reason == null) {
            wake();
        }
    }

    /** The vault opened: queue what has no row yet (the receipts from before this step), and carry on. */
    @EventListener(VaultUnlocked.class)
    void onUnlocked() {
        open = true;
        try {
            int queued = queueUnread();
            if (queued > 0) {
                log.info("Queued {} receipts whose text had not been looked at", queued);
            }
        } catch (RuntimeException e) {
            log.error("Queueing unread receipts failed ({}); it runs again at the next unlock",
                    e.getClass().getName());
        }
        wake();
    }

    /** A lock is starting: stop, and interrupt the reading in progress. Its row stays pending. */
    @EventListener(VaultLocking.class)
    void onLocking() {
        open = false;
        executor.getQueue().clear();
        Thread current = running;
        if (current != null) {
            current.interrupt();
        }
    }

    /**
     * A row for every receipt without one, and another chance for those that only lacked a reader.
     *
     * @return how many receipts were queued or marked
     */
    int queueUnread() {
        boolean canRead = reader.available();
        int added = jdbc.update("""
                INSERT INTO txn_receipt_text (receipt_id, state, reason)
                SELECT r.id,
                       CASE WHEN r.kind = 'PDF' OR NOT ? THEN 'NOT_READ' ELSE 'PENDING' END,
                       CASE WHEN r.kind = 'PDF' THEN 'PDF' WHEN NOT ? THEN 'NEEDS_MAC' END
                FROM txn_receipt r
                WHERE NOT EXISTS (SELECT 1 FROM txn_receipt_text x WHERE x.receipt_id = r.id)
                ON CONFLICT (receipt_id) DO NOTHING""", canRead, canRead);
        if (canRead) {
            added += jdbc.update("""
                    UPDATE txn_receipt_text SET state = 'PENDING', reason = NULL, queued_at = now()
                    WHERE state = 'NOT_READ' AND reason = 'NEEDS_MAC'""");
        }
        return added;
    }

    private ReceiptTextReason notReadReason(ReceiptKind kind) {
        if (kind == ReceiptKind.PDF) {
            return ReceiptTextReason.PDF;
        }
        return reader.available() ? null : ReceiptTextReason.NEEDS_MAC;
    }

    /** Asks the worker to look at the queue; returns at once. One run waits at most, and it sees everything. */
    private void wake() {
        executor.execute(() -> {
            running = Thread.currentThread();
            try {
                drain();
            } catch (RuntimeException e) {
                log.error("Reading receipts in the background stopped ({}); the next unlock or receipt resumes it",
                        e.getClass().getName());
            } finally {
                running = null;
                Thread.interrupted(); // a lock's interrupt must not reach the next run
            }
        });
    }

    private void drain() {
        while (open && !Thread.currentThread().isInterrupted()) {
            List<Long> next = jdbc.queryForList("""
                    SELECT receipt_id FROM txn_receipt_text WHERE state = 'PENDING'
                    ORDER BY receipt_id DESC LIMIT 1""", Long.class);
            if (next.isEmpty()) {
                return;
            }
            long receiptId = next.getFirst();
            try {
                if (!readOne(receiptId)) {
                    return; // the vault closed under it: pending, for the next unlock
                }
                Thread.sleep(properties.pauseMillis());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                if (!open) {
                    return;
                }
                // never the exception's message: it could quote what was being stored
                log.error("Reading receipt {} failed ({})", receiptId, e.getClass().getName());
                finish(receiptId, ReceiptTextState.FAILED, ReceiptTextReason.READER_FAILED, null, null);
            }
        }
    }

    /**
     * Reads one pending receipt and records what came of it.
     *
     * @return false when nothing could be decided because the vault is closed
     */
    private boolean readOne(long receiptId) throws InterruptedException {
        Located located = receipts.locate(receiptId).orElse(null);
        if (located == null) {
            // gone (its row here went with it), or the vault closed
            return open && jdbc.queryForObject("SELECT count(*) FROM txn_receipt WHERE id = ?", Integer.class,
                    receiptId) == 0;
        }
        ReceiptTextReason notRead = notReadReason(located.kind());
        if (notRead != null) {
            finish(receiptId, ReceiptTextState.NOT_READ, notRead, null, null);
            return true;
        }
        if (!Files.isRegularFile(located.path())) {
            finish(receiptId, ReceiptTextState.FAILED, ReceiptTextReason.FILE_MISSING, null, null);
            return true;
        }
        if (located.kind() == ReceiptKind.HEIC && !located.hasPreview()) {
            try {
                boolean made = receipts.storePreview(receiptId, previews, properties.previewTimeout());
                log.info("Receipt {}: preview {}", receiptId, made ? "stored" : "not made");
            } catch (RuntimeException e) {
                log.warn("Receipt {}: its preview could not be stored ({})", receiptId, e.getClass().getName());
            }
        }
        long started = System.nanoTime();
        Reading reading = reader.read(located.path(), properties.timeout());
        long millis = (System.nanoTime() - started) / 1_000_000;
        switch (reading) {
            case Text text -> {
                finish(receiptId, ReceiptTextState.READ, null, String.join("\n", text.lines()), text.reader());
                log.info("Receipt {}: text read ({} lines, {} ms)", receiptId, text.lines().size(), millis);
            }
            case NoText none -> {
                finish(receiptId, ReceiptTextState.NO_TEXT, null, null, none.reader());
                log.info("Receipt {}: no text found ({} ms)", receiptId, millis);
            }
            case Failed failed -> {
                finish(receiptId, ReceiptTextState.FAILED, failed.reason(), null, null);
                log.warn("Receipt {}: reading failed ({}, {} ms)", receiptId, failed.reason(), millis);
            }
        }
        return true;
    }

    /** One pending row's end. A row that is no longer pending (deleted, or already decided) is left alone. */
    private void finish(long receiptId, ReceiptTextState state, ReceiptTextReason reason, String text,
                        String readerName) {
        boolean wasRead = state == ReceiptTextState.READ || state == ReceiptTextState.NO_TEXT;
        // One statement: the text and its lines (V32, for search) are there together or not at all.
        jdbc.update("""
                WITH done AS (
                    UPDATE txn_receipt_text
                    SET state = ?, reason = ?, text = ?, reader = ?, read_at = CASE WHEN ? THEN now() END,
                        attempts = attempts + 1
                    WHERE receipt_id = ? AND state = 'PENDING'
                    RETURNING receipt_id, text)
                INSERT INTO txn_receipt_line (receipt_id, line_no, line)
                SELECT d.receipt_id, l.ord, l.line
                FROM done d CROSS JOIN LATERAL regexp_split_to_table(d.text, E'\\n') WITH ORDINALITY AS l(line, ord)
                WHERE d.text IS NOT NULL
                ON CONFLICT (receipt_id, line_no) DO UPDATE SET line = EXCLUDED.line""", state.name(),
                reason == null ? null : reason.name(), text, readerName, wasRead, receiptId);
    }

    // ------------------------------------------------------------------ tests

    /** For tests: a stand-in reader and preview maker. */
    public void use(ReceiptTextReader reader, ReceiptPreviewMaker previews) {
        this.reader = reader;
        this.previews = previews;
    }

    /** For tests: whether nothing is pending and nothing is being read. */
    public boolean idle() {
        return running == null && executor.getQueue().isEmpty() && jdbc.queryForObject(
                "SELECT count(*) FROM txn_receipt_text WHERE state = 'PENDING'", Integer.class) == 0;
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
