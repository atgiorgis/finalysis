package com.finalysis.receipt;

import com.finalysis.api.NotFoundException;
import com.finalysis.ingestion.StatementDeleted;
import com.finalysis.ingestion.UploadCheck;
import com.finalysis.receipt.ReceiptException.Problem;
import com.finalysis.vault.VaultFiles;
import com.finalysis.vault.VaultUnlocked;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Receipts (docs/plans/phase-10.md §20; ACC-03): a file inside the vault, {@code <mount>/receipts/<generated name>},
 * and a row of {@code txn_receipt} that names it. The only writer of both.
 *
 * <p><b>The vault covers the files.</b> The folder comes from {@link VaultFiles}, which answers only while the vault
 * is unlocked: locked, the encrypted volume is not mounted and there is no file to read; with the vault off there is
 * no encrypted volume at all, and a receipt is refused rather than written anywhere else.
 *
 * <p><b>What is stored</b> is what {@link ReceiptContent} returns: a file whose kind the bytes prove, an image
 * without its embedded metadata. Under a random name with the kind's extension, mode 0600, through a temporary file
 * and an atomic rename. The upload's own name is kept as metadata, cleaned, and is never part of a path.
 *
 * <p><b>Rows and files stay together</b> under one lock: an upload writes the file, then commits the row (and
 * removes the file if the row fails); a delete commits the row's delete, then removes the file. A statement's delete
 * cascades to its txns' receipt rows, so {@link #sweep} then removes every file no row names; it runs again each
 * time the vault opens, which heals a crash between a row and its file. The sweep holds the same lock, so it never
 * sees a file whose row is not committed yet.
 *
 * <p><b>A HEIC's preview</b> (§25, B) is a second file beside it, {@code <stored name>.preview.jpg}, written and
 * removed here under the same lock; {@code has_preview} says it exists. The receipt's text is not this class's:
 * {@link ReceiptTextService} is the only writer of {@code txn_receipt_text}, and this class reads its state, never
 * its text.
 *
 * <p>Logs ids, kinds and counts only: never a name, never a path.
 */
@Service
public class ReceiptService {

    /** Per file; the multipart limit ({@code spring.servlet.multipart.max-file-size}) refuses larger ones first. */
    public static final long MAX_BYTES = 10L * 1024 * 1024;
    /** Per transaction. */
    public static final int MAX_PER_TXN = 10;

    static final Pattern STORED_NAME = Pattern.compile("[0-9a-f]{32}\\.(jpg|png|heic|pdf)");
    /** A HEIC's JPEG preview (§25, B): the receipt's stored name and this. */
    static final String PREVIEW_SUFFIX = ".preview.jpg";

    private static final Logger log = LoggerFactory.getLogger(ReceiptService.class);
    /**
     * A receipt with where its text stands (§25.3): the state, reason, time and reader of {@code txn_receipt_text},
     * never its {@code text} column. A receipt whose row there isn't written yet is waiting to be read.
     */
    private static final String SELECT = """
            SELECT r.id, r.txn_id, r.original_name, r.kind, r.size_bytes, r.created_at, r.has_preview,
                   x.state AS text_state, x.reason AS text_reason, x.read_at AS text_read_at, x.reader AS text_reader
            FROM txn_receipt r LEFT JOIN txn_receipt_text x ON x.receipt_id = r.id
            """;
    private static final RowMapper<ReceiptResponse> RECEIPT = (rs, n) -> {
        ReceiptKind kind = ReceiptKind.valueOf(rs.getString("kind"));
        long size = rs.getLong("size_bytes");
        boolean preview = rs.getBoolean("has_preview");
        String state = rs.getString("text_state");
        String reason = rs.getString("text_reason");
        ReceiptTextState textState = state == null ? ReceiptTextState.PENDING : ReceiptTextState.valueOf(state);
        return new ReceiptResponse(rs.getLong("id"), rs.getLong("txn_id"), rs.getString("original_name"), kind, size,
                ByteText.of(size), kind.shownInline() || preview, rs.getObject("created_at", OffsetDateTime.class),
                preview, textState, reason == null ? null : ReceiptTextReason.valueOf(reason).sentence(),
                textState == ReceiptTextState.FAILED, rs.getObject("text_read_at", OffsetDateTime.class),
                rs.getString("text_reader"));
    };

    private final JdbcTemplate jdbc;
    private final VaultFiles vaultFiles;
    private final ReceiptProperties properties;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final ReentrantLock lock = new ReentrantLock();
    private final SecureRandom random = new SecureRandom();
    /** The vault volume's free bytes; a test replaces it to stand for a full volume. */
    private LongSupplier freeBytes;

    ReceiptService(JdbcTemplate jdbc, VaultFiles vaultFiles, ReceiptProperties properties,
                   PlatformTransactionManager transactions, ApplicationEventPublisher events) {
        this.events = events;
        this.jdbc = jdbc;
        this.vaultFiles = vaultFiles;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactions);
        this.freeBytes = () -> vaultFiles.space().map(VaultFiles.Space::freeBytes).orElse(0L);
    }

    /** A stored receipt's bytes, with what to serve them as. */
    public record StoredFile(long id, ReceiptKind kind, byte[] bytes, boolean preview) {

        /** A generated name for the download: never the uploaded one. */
        public String downloadName() {
            return "receipt-" + id + (preview ? "-preview." : ".") + kind.extension();
        }
    }

    /** Where a receipt's file is, for the code that reads its text (§25.3). Never leaves this package. */
    record Located(long id, ReceiptKind kind, Path path, boolean hasPreview) {
    }

    /** A receipt file of a marked transaction, for the tax export's ZIP. */
    public record ExportFile(long txnId, long receiptId, ReceiptKind kind, Path path) {
    }

    /**
     * Attaches one file to a transaction.
     *
     * @param originalName the upload's file name; cleaned and kept as metadata only
     * @throws NotFoundException for an unknown txn
     * @throws ReceiptException  the vault is off, the file is not a JPEG, PNG, HEIC or PDF, is empty or over 10 MB,
     *                           the txn already has {@value #MAX_PER_TXN}, or the vault has no room for it
     */
    public ReceiptResponse attach(long txnId, String originalName, byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw new ReceiptException(Problem.TOO_LARGE, "A receipt can be at most 10 MB.");
        }
        if (bytes.length == 0) {
            throw ReceiptException.unsupported("The file is empty.");
        }
        requireTxn(txnId);
        Path directory = vaultFiles.receiptsDirectory().orElseThrow(ReceiptService::noVault);
        ReceiptContent.Cleaned cleaned = ReceiptContent.inspect(bytes);
        byte[] stored = cleaned.bytes();
        String name = UploadCheck.cleanFileName(originalName);
        String shown = name.isEmpty() ? "receipt." + cleaned.kind().extension() : name;

        lock.lock();
        try {
            if (count(txnId) >= MAX_PER_TXN) {
                throw new ReceiptException(Problem.TOO_MANY, "A transaction can have at most " + MAX_PER_TXN
                        + " receipts. Delete one to attach another.");
            }
            long free = freeBytes.getAsLong();
            if (free - stored.length < properties.minFreeBytes()) {
                throw new ReceiptException(Problem.NO_ROOM, "The vault doesn't have room for this file: it is "
                        + ByteText.of(stored.length) + " and " + ByteText.of(free) + " are free, of which "
                        + ByteText.of(properties.minFreeBytes()) + " are kept for the database. Nothing was stored.");
            }
            String storedName = HexFormat.of().formatHex(randomBytes()) + "." + cleaned.kind().extension();
            Path target = write(directory, storedName, stored);
            try {
                Long id = transaction.execute(status -> jdbc.queryForObject("""
                        INSERT INTO txn_receipt (txn_id, stored_name, original_name, kind, size_bytes, sha256)
                        VALUES (?, ?, ?, ?, ?, ?) RETURNING id""", Long.class, txnId, storedName, shown,
                        cleaned.kind().name(), stored.length, sha256(stored)));
                log.info("Attached receipt {} ({}, {} bytes) to txn {}", id, cleaned.kind(), stored.length, txnId);
                stored(id, cleaned.kind());
                return jdbc.queryForObject(SELECT + "WHERE r.id = ?", RECEIPT, id);
            } catch (RuntimeException e) {
                deleteQuietly(target);
                throw e;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Tells the text queue (§25.3). The receipt is stored whatever happens here: reading is in the background and a
     * queue that can't take it now takes it at the next unlock.
     */
    private void stored(long id, ReceiptKind kind) {
        try {
            events.publishEvent(new ReceiptStored(id, kind));
        } catch (RuntimeException e) {
            log.error("Receipt {} was stored but not queued for reading ({}); the next unlock queues it", id,
                    e.getClass().getName());
        }
    }

    /** One receipt of a transaction. */
    public ReceiptResponse get(long txnId, long receiptId) {
        return jdbc.query(SELECT + "WHERE r.id = ? AND r.txn_id = ?", RECEIPT, receiptId, txnId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Receipt", receiptId));
    }

    /** The transaction's receipts, oldest first. */
    public List<ReceiptResponse> list(long txnId) {
        requireTxn(txnId);
        return jdbc.query(SELECT + "WHERE r.txn_id = ? ORDER BY r.id", RECEIPT, txnId);
    }

    /**
     * A receipt's bytes, read through its transaction: a receipt id under another transaction is not found.
     *
     * @throws NotFoundException for an unknown receipt of this txn
     * @throws ReceiptException  the vault is off, or the row's file is gone
     */
    public StoredFile file(long txnId, long receiptId) {
        return file(txnId, receiptId, false);
    }

    /**
     * A receipt's bytes, or with {@code preview} the JPEG made from a HEIC (§25, B).
     *
     * @throws NotFoundException for an unknown receipt of this txn, or a preview of a receipt that has none
     * @throws ReceiptException  the vault is off, or the row's file is gone
     */
    public StoredFile file(long txnId, long receiptId, boolean preview) {
        List<String[]> rows = jdbc.query(
                "SELECT stored_name, kind, has_preview FROM txn_receipt WHERE id = ? AND txn_id = ?",
                (rs, n) -> new String[] {rs.getString(1), rs.getString(2), String.valueOf(rs.getBoolean(3))},
                receiptId, txnId);
        if (rows.isEmpty() || preview && !Boolean.parseBoolean(rows.getFirst()[2])) {
            throw new NotFoundException("Receipt", receiptId);
        }
        Path directory = vaultFiles.receiptsDirectory().orElseThrow(ReceiptService::noVault);
        try {
            if (preview) {
                return new StoredFile(receiptId, ReceiptKind.JPEG,
                        Files.readAllBytes(previewOf(resolve(directory, rows.getFirst()[0]))), true);
            }
            return new StoredFile(receiptId, ReceiptKind.valueOf(rows.getFirst()[1]),
                    Files.readAllBytes(resolve(directory, rows.getFirst()[0])), false);
        } catch (NoSuchFileException e) {
            throw new ReceiptException(Problem.FILE_MISSING, "This receipt's file is no longer in the vault.");
        } catch (IOException e) {
            throw new UncheckedIOException("a receipt could not be read", e);
        }
    }

    /**
     * Deletes a receipt: its row, then its file.
     *
     * @throws NotFoundException for an unknown receipt of this txn
     */
    public void delete(long txnId, long receiptId) {
        lock.lock();
        try {
            List<String> names = transaction.execute(status -> jdbc.queryForList(
                    "DELETE FROM txn_receipt WHERE id = ? AND txn_id = ? RETURNING stored_name", String.class,
                    receiptId, txnId));
            if (names == null || names.isEmpty()) {
                throw new NotFoundException("Receipt", receiptId);
            }
            vaultFiles.receiptsDirectory().ifPresent(directory -> {
                Path file = resolve(directory, names.getFirst());
                deleteQuietly(file);
                deleteQuietly(previewOf(file));
            });
            log.info("Deleted receipt {} of txn {}", receiptId, txnId);
        } finally {
            lock.unlock();
        }
    }

    /** Room in the vault, and what the receipts take of it. */
    public ReceiptStorageResponse storage() {
        long count = jdbc.queryForObject("SELECT count(*) FROM txn_receipt", Long.class);
        long bytes = jdbc.queryForObject("SELECT coalesce(sum(size_bytes), 0) FROM txn_receipt", Long.class);
        return vaultFiles.space()
                .map(space -> {
                    long used = space.totalBytes() - space.freeBytes();
                    return new ReceiptStorageResponse(true, space.totalBytes(), ByteText.of(space.totalBytes()), used,
                            ByteText.of(used), space.freeBytes(), ByteText.of(space.freeBytes()), count, bytes,
                            ByteText.of(bytes));
                })
                .orElseGet(() -> new ReceiptStorageResponse(false, null, null, null, null, null, null, count, bytes,
                        ByteText.of(bytes)));
    }

    /**
     * The receipt files of the transactions marked tax deductible in a year, oldest transaction first, for the
     * export's ZIP (§20.4). Empty with the vault off.
     */
    public List<ExportFile> markedIn(int year) {
        Path directory = vaultFiles.receiptsDirectory().orElse(null);
        if (directory == null) {
            return List.of();
        }
        return jdbc.query("""
                SELECT r.txn_id, r.id, r.kind, r.stored_name
                FROM txn_receipt r JOIN txn t ON t.id = r.txn_id
                WHERE t.tax_deductible AND t.txn_date >= make_date(?, 1, 1) AND t.txn_date < make_date(?, 1, 1)
                ORDER BY t.txn_date, t.id, r.id""",
                (rs, n) -> new ExportFile(rs.getLong(1), rs.getLong(2), ReceiptKind.valueOf(rs.getString(3)),
                        resolve(directory, rs.getString(4))), year, year + 1);
    }

    // ------------------------------------------------------------------ for the text reader (§25)

    /** Where a receipt's file is. Empty for a receipt that is gone, and while the vault is locked or off. */
    Optional<Located> locate(long receiptId) {
        Path directory = vaultFiles.receiptsDirectory().orElse(null);
        if (directory == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT kind, stored_name, has_preview FROM txn_receipt WHERE id = ?",
                (rs, n) -> new Located(receiptId, ReceiptKind.valueOf(rs.getString(1)),
                        resolve(directory, rs.getString(2)), rs.getBoolean(3)), receiptId).stream().findFirst();
    }

    /**
     * Makes and stores a HEIC receipt's JPEG preview, {@code <stored name>.preview.jpg} beside it: owner-only like
     * the receipt, cleaned of metadata like any JPEG, and only if the vault keeps its room for the database. The
     * conversion runs outside the lock, into a temporary file in the same folder, so an upload never waits for it.
     *
     * @return whether the receipt has a preview now
     */
    boolean storePreview(long receiptId, ReceiptPreviewMaker maker, Duration limit) throws InterruptedException {
        Located located = locate(receiptId).orElse(null);
        if (located == null || located.kind() != ReceiptKind.HEIC || !maker.available()) {
            return false;
        }
        if (located.hasPreview()) {
            return true;
        }
        Path directory = located.path().getParent();
        Path made = directory.resolve("." + located.path().getFileName() + ".preview.tmp");
        try {
            if (!maker.jpegFrom(located.path(), made, limit)) {
                return false;
            }
            byte[] raw = Files.readAllBytes(made);
            if (raw.length == 0 || raw.length > MAX_BYTES) {
                return false;
            }
            ReceiptContent.Cleaned cleaned = ReceiptContent.inspect(raw);
            if (cleaned.kind() != ReceiptKind.JPEG) {
                return false;
            }
            lock.lock();
            try {
                if (freeBytes.getAsLong() - cleaned.bytes().length < properties.minFreeBytes()) {
                    return false;
                }
                Path target = previewOf(located.path());
                writeTo(directory, target, cleaned.bytes());
                Integer updated = transaction.execute(status -> jdbc.update(
                        "UPDATE txn_receipt SET has_preview = true WHERE id = ?", receiptId));
                if (updated == null || updated == 0) { // deleted meanwhile
                    deleteQuietly(target);
                    return false;
                }
                return true;
            } finally {
                lock.unlock();
            }
        } catch (ReceiptException e) {
            return false; // not a JPEG after all
        } catch (IOException e) {
            throw new UncheckedIOException("a receipt's preview could not be stored", e);
        } finally {
            deleteQuietly(made);
        }
    }

    private static Path previewOf(Path receipt) {
        return receipt.resolveSibling(receipt.getFileName() + PREVIEW_SUFFIX);
    }

    // ------------------------------------------------------------------ files without a row

    /** A deleted statement took its txns' receipt rows with it: their files go now. After commit. */
    @TransactionalEventListener // AFTER_COMMIT
    void onStatementDeleted(StatementDeleted event) {
        sweepQuietly("the delete of statement " + event.statementId());
    }

    /** Each time the vault opens: whatever a crash left between a row and its file. */
    @EventListener(VaultUnlocked.class)
    void onUnlocked() {
        sweepQuietly("unlock");
    }

    private void sweepQuietly(String after) {
        try {
            int removed = sweep();
            if (removed > 0) {
                log.info("Removed {} receipt files without a row after {}", removed, after);
            }
        } catch (RuntimeException e) {
            log.error("Sweeping receipt files after {} failed ({}); it runs again at the next unlock", after,
                    e.getClass().getName());
        }
    }

    /**
     * Deletes every file in the receipts folder that no row names, and any temporary file an interrupted upload
     * left. Only files with a generated name are touched: nothing else in the folder is this code's.
     *
     * @return how many files were removed
     */
    int sweep() {
        Path directory = vaultFiles.receiptsDirectory().orElse(null);
        if (directory == null || !Files.isDirectory(directory)) {
            return 0;
        }
        lock.lock();
        try {
            Set<String> named = new HashSet<>(jdbc.queryForList("SELECT stored_name FROM txn_receipt", String.class));
            int removed = 0;
            try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                for (Path file : files) {
                    String name = file.getFileName().toString();
                    boolean temporary = name.startsWith(".") && name.endsWith(".tmp");
                    boolean preview = name.endsWith(PREVIEW_SUFFIX);
                    String receipt = preview ? name.substring(0, name.length() - PREVIEW_SUFFIX.length()) : name;
                    if (temporary || STORED_NAME.matcher(receipt).matches() && !named.contains(receipt)) {
                        Files.deleteIfExists(file);
                        removed += temporary || preview ? 0 : 1; // a preview goes with its receipt, uncounted
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("the receipts folder could not be read", e);
            }
            return removed;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ helpers

    /** For tests: what the vault volume reports as free. */
    public void useFreeBytes(LongSupplier freeBytes) {
        this.freeBytes = freeBytes;
    }

    private void requireTxn(long txnId) {
        Integer found = jdbc.queryForObject("SELECT count(*) FROM txn WHERE id = ?", Integer.class, txnId);
        if (found == null || found == 0) {
            throw new NotFoundException("Transaction", txnId);
        }
    }

    private int count(long txnId) {
        return jdbc.queryForObject("SELECT count(*) FROM txn_receipt WHERE txn_id = ?", Integer.class, txnId);
    }

    private static ReceiptException noVault() {
        return new ReceiptException(Problem.NO_VAULT,
                "Receipts are kept in the encrypted vault, and it is off. Nothing was stored.");
    }

    /** A stored name inside the folder; a name that isn't a generated one is never turned into a path. */
    private static Path resolve(Path directory, String storedName) {
        if (!STORED_NAME.matcher(storedName).matches()) {
            throw new IllegalStateException("not a stored receipt name");
        }
        return directory.resolve(storedName);
    }

    private Path write(Path directory, String storedName, byte[] bytes) {
        return writeTo(directory, resolve(directory, storedName), bytes);
    }

    private Path writeTo(Path directory, Path target, byte[] bytes) {
        Path temp = directory.resolve("." + target.getFileName() + ".tmp");
        try {
            Files.createDirectories(directory);
            Files.createFile(temp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            return target;
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new UncheckedIOException("the receipt could not be stored", e);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.error("A receipt file could not be deleted ({}); the next sweep removes it", e.getClass().getName());
        }
    }

    private byte[] randomBytes() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
