package com.finalysis.receipt;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Reads the printed text of a receipt image (docs/plans/phase-10.md §25.3). The one seam between the queue and
 * storage ({@link ReceiptTextService}) and whatever does the reading: {@link MacVisionReader} today; a Swift helper,
 * or Tesseract on another platform, would be another implementation and nothing else would change.
 *
 * <p>An implementation runs on this computer and sends nothing anywhere. It logs nothing it read.
 */
public interface ReceiptTextReader {

    /** Whether this computer can read at all. False: receipts are marked "not read", with the reason. */
    boolean available();

    /**
     * Reads one image.
     *
     * @param image a receipt's file inside the vault, under its generated name
     * @param limit how long the reading may take before it is stopped and reported as {@code TIMED_OUT}
     * @throws InterruptedException when the worker is stopped (the vault is locking); nothing is recorded
     */
    Reading read(Path image, Duration limit) throws InterruptedException;

    /** What a reading came to. */
    sealed interface Reading permits Text, NoText, Failed {
    }

    /**
     * The lines found, in the order the reader returned them, and what read them.
     *
     * @param reader the reader's name and version, stored beside the text
     */
    record Text(List<String> lines, String reader) implements Reading {

        public Text {
            lines = List.copyOf(lines);
        }

        /** Never the lines: this may end up in a log line or an exception message. */
        @Override
        public String toString() {
            return "Text[" + lines.size() + " lines]";
        }
    }

    /** The image was read and has no readable text. */
    record NoText(String reader) implements Reading {
    }

    /** The reading failed. */
    record Failed(ReceiptTextReason reason) implements Reading {
    }
}
