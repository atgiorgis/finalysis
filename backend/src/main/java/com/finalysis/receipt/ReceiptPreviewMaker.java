package com.finalysis.receipt;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Makes the JPEG a browser can draw from a HEIC receipt (docs/plans/phase-10.md §25, B). {@link SipsPreviewMaker}
 * today. On this computer only; both files are inside the vault.
 */
public interface ReceiptPreviewMaker {

    boolean available();

    /**
     * Writes {@code target} as a JPEG of {@code heic}.
     *
     * @param heic   a HEIC receipt's file inside the vault, under its generated name
     * @param target a temporary file in the same folder; {@link ReceiptService} cleans and renames it
     * @return whether {@code target} was written
     * @throws InterruptedException when the worker is stopped
     */
    boolean jpegFrom(Path heic, Path target, Duration limit) throws InterruptedException;
}
