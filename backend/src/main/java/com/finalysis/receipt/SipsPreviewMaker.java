package com.finalysis.receipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A HEIC receipt as a JPEG, made by macOS's own {@code sips} (docs/plans/phase-10.md §25.2). The only code that
 * starts it. The command is fixed but for two paths, both inside the vault's receipts folder and both under names
 * this app generated; the process has an empty environment and its output is discarded.
 */
final class SipsPreviewMaker implements ReceiptPreviewMaker {

    static final String SIPS = "/usr/bin/sips";
    private static final Pattern HEIC_NAME = Pattern.compile("[0-9a-f]{32}\\.heic");
    private static final Pattern TARGET_NAME = Pattern.compile("\\.[0-9a-f]{32}\\.heic\\.preview\\.tmp");

    private static final Logger log = LoggerFactory.getLogger(SipsPreviewMaker.class);

    private final ChildProcess process;
    private final boolean available;

    SipsPreviewMaker(ChildProcess process) {
        this(process, System.getProperty("os.name", "").startsWith("Mac") && Files.isExecutable(Path.of(SIPS)));
    }

    SipsPreviewMaker(ChildProcess process, boolean available) {
        this.process = process;
        this.available = available;
    }

    @Override
    public boolean available() {
        return available;
    }

    List<String> command(Path heic, Path target) {
        if (!heic.isAbsolute() || !HEIC_NAME.matcher(heic.getFileName().toString()).matches()
                || !TARGET_NAME.matcher(target.getFileName().toString()).matches()
                || !heic.getParent().equals(target.getParent())) {
            throw new IllegalArgumentException("not a stored HEIC receipt and its preview");
        }
        return List.of(SIPS, "-s", "format", "jpeg", "-s", "formatOptions", "85", heic.toString(), "--out",
                target.toString());
    }

    @Override
    public boolean jpegFrom(Path heic, Path target, Duration limit) throws InterruptedException {
        try {
            ChildProcess.Outcome outcome = process.run(command(heic, target), limit, 0);
            if (outcome.timedOut() || outcome.exitCode() != 0) {
                log.warn("A HEIC preview was not made ({})", outcome.timedOut() ? "timed out"
                        : "exit code " + outcome.exitCode());
                return false;
            }
            return Files.isRegularFile(target);
        } catch (IOException e) {
            log.warn("A HEIC preview could not be started ({})", e.getClass().getName());
            return false;
        }
    }
}
