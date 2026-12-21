package com.finalysis.receipt;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a receipt with macOS's own text recognition (the Vision framework), on this computer
 * (docs/plans/phase-10.md §25.2). The only code that starts {@code osascript}.
 *
 * <p><b>The command is fixed.</b> {@code /usr/bin/osascript -l JavaScript -e <script> <path>}: the script is a
 * resource shipped inside the app ({@code receipt/read-text.js}), read once; the one variable is the path, and a path
 * is accepted only if it is absolute and its file name is a generated receipt name (32 hex digits and an image
 * extension). Nothing of the user's file name or the image's contents can reach the command line. The process runs
 * with an empty environment.
 *
 * <p><b>The text</b> comes back on the process's standard output as one line of JSON and is returned to the caller.
 * It is never logged, not on success and not on failure: a failure is one of {@link ReceiptTextReason}'s codes and
 * the log line carries an exit code or a class name at most.
 *
 * <p>Needs nothing installed: {@code osascript} and Vision are part of macOS (text recognition since 10.15).
 */
final class MacVisionReader implements ReceiptTextReader {

    static final String OSASCRIPT = "/usr/bin/osascript";
    static final Pattern IMAGE_NAME = Pattern.compile("[0-9a-f]{32}\\.(jpg|png|heic)");
    /** The text column's limit; a receipt is a few hundred characters. */
    static final int MAX_CHARACTERS = 100_000;
    private static final int MAX_OUTPUT_BYTES = 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(MacVisionReader.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChildProcess process;
    private final String script;
    private final boolean available;

    MacVisionReader(ChildProcess process) {
        this(process, System.getProperty("os.name", "").startsWith("Mac") && Files.isExecutable(Path.of(OSASCRIPT)));
    }

    MacVisionReader(ChildProcess process, boolean available) {
        this.process = process;
        this.available = available;
        try (InputStream in = MacVisionReader.class.getResourceAsStream("/receipt/read-text.js")) {
            if (in == null) {
                throw new IllegalStateException("the receipt text script is missing from the app");
            }
            this.script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public boolean available() {
        return available;
    }

    /** The whole command for one image: every element fixed but the last. */
    List<String> command(Path image) {
        if (!image.isAbsolute() || !IMAGE_NAME.matcher(image.getFileName().toString()).matches()) {
            throw new IllegalArgumentException("not a stored receipt image");
        }
        return List.of(OSASCRIPT, "-l", "JavaScript", "-e", script, image.toString());
    }

    @Override
    public Reading read(Path image, Duration limit) throws InterruptedException {
        List<String> command = command(image);
        ChildProcess.Outcome outcome;
        try {
            outcome = process.run(command, limit, MAX_OUTPUT_BYTES);
        } catch (IOException e) {
            log.warn("The text reader could not be started ({})", e.getClass().getName());
            return new Failed(ReceiptTextReason.READER_FAILED);
        }
        if (outcome.timedOut()) {
            return new Failed(ReceiptTextReason.TIMED_OUT);
        }
        if (outcome.exitCode() != 0) {
            log.warn("The text reader ended with exit code {}", outcome.exitCode());
            return new Failed(ReceiptTextReason.READER_FAILED);
        }
        JsonNode answer;
        try {
            answer = JSON.readTree(outcome.output());
        } catch (JacksonException e) {
            // the exception's own message can quote what it failed to parse: only that it happened is logged
            log.warn("The text reader's answer could not be understood");
            return new Failed(ReceiptTextReason.READER_FAILED);
        }
        if (answer == null || !answer.isObject() || !answer.path("ok").isBoolean()) {
            log.warn("The text reader's answer could not be understood");
            return new Failed(ReceiptTextReason.READER_FAILED);
        }
        if (!answer.path("ok").asBoolean()) {
            return new Failed(ReceiptTextReason.NOT_AN_IMAGE);
        }
        String reader = "macOS Vision, revision " + answer.path("revision").asInt(0) + " (macOS "
                + System.getProperty("os.version", "?") + ")";
        List<String> lines = new ArrayList<>();
        int characters = 0;
        for (JsonNode node : answer.path("lines")) {
            String line = clean(node.asString(""));
            if (line.isEmpty()) {
                continue;
            }
            if (characters + line.length() + 1 > MAX_CHARACTERS) {
                break;
            }
            characters += line.length() + 1;
            lines.add(line);
        }
        return lines.isEmpty() ? new NoText(reader) : new Text(lines, reader);
    }

    /** One line without control characters (the database refuses a NUL), trimmed. */
    private static String clean(String line) {
        StringBuilder out = new StringBuilder(line.length());
        line.codePoints().forEach(c -> out.appendCodePoint(Character.isISOControl(c) ? ' ' : c));
        return out.toString().strip();
    }
}
