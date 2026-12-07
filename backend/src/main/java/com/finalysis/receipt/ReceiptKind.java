package com.finalysis.receipt;

/**
 * What a receipt file is, decided from its bytes ({@link ReceiptContent}). The extension it is stored under and the
 * content type it is served with are these constants and nothing an upload said.
 */
public enum ReceiptKind {
    JPEG("jpg", "image/jpeg", true),
    PNG("png", "image/png", true),
    HEIC("heic", "image/heic", false),
    PDF("pdf", "application/pdf", false);

    private final String extension;
    private final String contentType;
    private final boolean shownInline;

    ReceiptKind(String extension, String contentType, boolean shownInline) {
        this.extension = extension;
        this.contentType = contentType;
        this.shownInline = shownInline;
    }

    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }

    /** Whether the app's viewer draws it in an {@code <img>}; the others are offered as a download. */
    public boolean shownInline() {
        return shownInline;
    }
}
