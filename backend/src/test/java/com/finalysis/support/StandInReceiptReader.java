package com.finalysis.support;

import com.finalysis.receipt.ReceiptPreviewMaker;
import com.finalysis.receipt.ReceiptTextReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A reader and a preview maker for tests of everything around the reading (docs/plans/phase-10.md §25.5): no
 * process, no macOS. It answers what the test says, records every path it was given and how many readings ran at
 * once, and can hold a reading until the test lets it go.
 */
public final class StandInReceiptReader implements ReceiptTextReader, ReceiptPreviewMaker {

    public static final String NAME = "stand-in reader 1";

    public final List<Path> read = new CopyOnWriteArrayList<>();
    public final List<Path> previewed = new CopyOnWriteArrayList<>();
    public final AtomicInteger mostAtOnce = new AtomicInteger();
    public final AtomicInteger interrupted = new AtomicInteger();
    private final AtomicInteger running = new AtomicInteger();
    private volatile boolean available = true;
    private volatile Function<Path, Reading> answer = path -> new Text(List.of("STAND-IN"), NAME);
    private volatile byte[] preview;
    private volatile CountDownLatch entered = new CountDownLatch(0);
    private volatile CountDownLatch gate = new CountDownLatch(0);

    public StandInReceiptReader answering(Function<Path, Reading> answer) {
        this.answer = answer;
        return this;
    }

    public StandInReceiptReader lines(String... lines) {
        return answering(path -> new Text(List.of(lines), NAME));
    }

    public StandInReceiptReader available(boolean available) {
        this.available = available;
        return this;
    }

    /** The bytes "sips" writes for any HEIC; null: no preview is made. */
    public StandInReceiptReader preview(byte[] jpeg) {
        this.preview = jpeg;
        return this;
    }

    /** Every reading from now waits inside the reader until {@link #release}. */
    public void hold() {
        entered = new CountDownLatch(1);
        gate = new CountDownLatch(1);
    }

    /** Waits until a reading is inside the reader. */
    public boolean awaitEntered(Duration limit) throws InterruptedException {
        return entered.await(limit.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    public void release() {
        gate.countDown();
    }

    @Override
    public boolean available() {
        return available;
    }

    @Override
    public Reading read(Path image, Duration limit) throws InterruptedException {
        read.add(image);
        mostAtOnce.accumulateAndGet(running.incrementAndGet(), Math::max);
        try {
            entered.countDown();
            gate.await();
            return answer.apply(image);
        } catch (InterruptedException e) {
            interrupted.incrementAndGet();
            throw e;
        } finally {
            running.decrementAndGet();
        }
    }

    @Override
    public boolean jpegFrom(Path heic, Path target, Duration limit) {
        previewed.add(heic);
        byte[] bytes = preview;
        if (bytes == null) {
            return false;
        }
        try {
            Files.write(target, bytes);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
