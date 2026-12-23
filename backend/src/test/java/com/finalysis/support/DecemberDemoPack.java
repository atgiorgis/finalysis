package com.finalysis.support;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The December 2026 demo pack (docs/plans/phase-10.md §27): October and November 2026 after edition 2 (the catch-up),
 * six December files for the Import tab, and the lines of three receipts. Its rows are not committed;
 * {@code scripts/gen-demo-pack.py} writes them from the seed in {@code sample-data/demo-december.lock} and refuses a
 * result whose checksum isn't the lock's, or an answer key ({@code docs/demo/december-answer-key.md}) that isn't the
 * one it computes. This runs the script once per JVM, into {@code target/demo-december}, and reads what it wrote.
 * Needs {@code python3}, as {@link SampleEdition2} does.
 */
public final class DecemberDemoPack {

    public static final Path SCRIPT = SampleEdition2.REPOSITORY.resolve("scripts/gen-demo-pack.py");
    public static final Path LOCK = SampleEdition2.REPOSITORY.resolve("sample-data/demo-december.lock");
    public static final Path ANSWER_KEY = SampleEdition2.REPOSITORY.resolve("docs/demo/december-answer-key.md");
    /** Where the owner's copy is generated, and where the receipts are drawn on request. */
    public static final Path OWNERS_FOLDER = SampleEdition2.REPOSITORY.resolve("sample-data/demo-december");
    private static final Path OUT = Path.of("target", "demo-december").toAbsolutePath();

    private static Path generated;

    private DecemberDemoPack() {
    }

    /**
     * One receipt of the pack.
     *
     * @param format        "jpg" or "png"
     * @param turnedDegrees how far the page is turned, clockwise; 0 for an upright one
     * @param lines         its printed lines, an empty one for a gap
     */
    public record Receipt(String name, String format, int turnedDegrees, String account, String date,
                          String description, String amount, List<String> lines) {

        public String fileName() {
            return name + "." + format;
        }
    }

    /** The generated folder; the first call runs the generator, which checks the result against the lock and key. */
    public static synchronized Path directory() {
        if (generated == null) {
            run(OUT);
            generated = OUT;
        }
        return generated;
    }

    /** Runs the generator into {@code out}; fails unless it exits 0. */
    public static String run(Path out, String... extra) {
        try {
            List<String> command = new ArrayList<>(List.of("python3", SCRIPT.toString(), "--out", out.toString()));
            command.addAll(List.of(extra));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("scripts/gen-demo-pack.py failed:\n" + output);
            }
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException("python3 is needed to generate the December demo pack", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The lock's values: pack, seed, edition2, transactions, sha256. */
    public static Map<String, String> lock() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : lines(LOCK)) {
            if (!line.startsWith("#") && line.contains("=")) {
                values.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        return values;
    }

    /** {@code answer-key.csv}: file, account, date, description, amount, category, is_transfer, tags, rules. */
    public static List<String[]> answerKey() {
        return rows("answer-key.csv");
    }

    /** The catch-up's manifest: file, account, period start and end, opening and closing balance. */
    public static List<String[]> catchUp() {
        return rows("catch-up/statements-manifest.csv");
    }

    /**
     * The December files in the order a batch imports them: file, account, format, period start and end, opening
     * and closing balance, transactions, money in, money out, and how the batch comes to suggest the account.
     */
    public static List<String[]> december() {
        return rows("december-manifest.csv");
    }

    /** The account the vault doesn't have yet: slug, name, institution, type, last four. */
    public static String[] newAccount() {
        return rows("accounts.csv").getFirst();
    }

    public static List<String> withheld() {
        return rows("withheld.csv").stream().map(cells -> cells[0]).toList();
    }

    /** {@code expected.json}: the answer key's figures, for the tests. */
    public static JsonNode expected() {
        return JsonMapper.builder().build().readTree(String.join("\n", lines(directory().resolve("expected.json"))));
    }

    public static byte[] file(String relativePath) {
        try {
            return Files.readAllBytes(directory().resolve(relativePath));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static List<Receipt> receipts() {
        return rows("receipts.csv").stream().map(c -> new Receipt(c[0], c[1], Integer.parseInt(c[2]), c[4], c[5],
                c[6], c[7], lines(directory().resolve("receipt-text").resolve(c[0] + ".txt")))).toList();
    }

    // ------------------------------------------------------------------ the receipts' pictures

    /**
     * A receipt as a picture: a white page 900 wide with its lines in black, one under the other, as
     * {@link ReceiptFiles#printed} draws its page, and turned by {@link Receipt#turnedDegrees()} the way a receipt
     * lies crooked under a phone. Never a real document.
     */
    public static BufferedImage picture(Receipt receipt) {
        int pitch = 54;
        BufferedImage page = new BufferedImage(900, 200 + receipt.lines().size() * pitch, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = page.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, page.getWidth(), page.getHeight());
        g.setColor(Color.BLACK);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 36));
        for (int i = 0; i < receipt.lines().size(); i++) {
            g.drawString(receipt.lines().get(i), 110, 130 + i * pitch);
        }
        g.dispose();
        if (receipt.turnedDegrees() == 0) {
            return page;
        }
        BufferedImage turned = new BufferedImage(page.getWidth() + 120, page.getHeight() + 120,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D t = turned.createGraphics();
        t.setColor(new Color(236, 234, 228)); // the table under the receipt
        t.fillRect(0, 0, turned.getWidth(), turned.getHeight());
        t.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        t.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        t.rotate(Math.toRadians(receipt.turnedDegrees()), turned.getWidth() / 2.0, turned.getHeight() / 2.0);
        t.drawImage(page, 60, 60, null);
        t.dispose();
        return turned;
    }

    /** The receipt's file, as JPEG or PNG. */
    public static byte[] image(Receipt receipt) {
        return ReceiptFiles.file(picture(receipt), receipt.format());
    }

    private static List<String[]> rows(String file) {
        return lines(directory().resolve(file)).stream().skip(1).map(line -> line.split(",", -1)).toList();
    }

    private static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
