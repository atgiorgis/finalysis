package com.finalysis.receipt;

/**
 * Why a receipt's text is {@link ReceiptTextState#FAILED} or {@link ReceiptTextState#NOT_READ}: a fixed set, each
 * with the sentence the user reads. Nothing here ever quotes a file's name, its path or anything read from it.
 */
public enum ReceiptTextReason {
    PDF("PDF receipts aren't read yet; only images are."),
    NEEDS_MAC("Not read: reading a receipt's text uses macOS's own text recognition, so it needs a Mac."),
    TIMED_OUT("Reading took too long and was stopped."),
    NOT_AN_IMAGE("macOS couldn't open this image to read it."),
    READER_FAILED("The text reader stopped without an answer."),
    FILE_MISSING("This receipt's file is no longer in the vault.");

    private final String sentence;

    ReceiptTextReason(String sentence) {
        this.sentence = sentence;
    }

    public String sentence() {
        return sentence;
    }
}
