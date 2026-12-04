package com.finalysis.support;

import com.finalysis.account.AccountType;
import com.finalysis.analytics.SampleDataImport;
import com.finalysis.analytics.SampleDataImport.SampleAccount;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

/**
 * Edition 2 of the synthetic sample data (docs/plans/phase-10.md §14): ten years, six accounts, about 10,000
 * transactions. Its rows are not committed; {@code scripts/gen-sample-data.py} writes them from the seed in
 * {@code sample-data/edition-2.lock} and refuses a result whose checksum isn't the lock's. This runs the script once
 * per JVM, into {@code target/sample-edition-2}, and reads what it wrote. Needs {@code python3} (3.8 or later, the
 * standard library only), which macOS's developer tools provide.
 */
public final class SampleEdition2 {

    public static final Path REPOSITORY = ImportTestSupport.SAMPLE_DATA.toAbsolutePath().normalize().getParent();
    public static final Path SCRIPT = REPOSITORY.resolve("scripts/gen-sample-data.py");
    public static final Path LOCK = REPOSITORY.resolve("sample-data/edition-2.lock");
    /** The accounts' names as a user would name them, as {@code ChatEvalSeeder} names edition 1's. */
    private static final Path OUT = Path.of("target", "sample-edition-2").toAbsolutePath();

    private static Path generated;

    private SampleEdition2() {
    }

    /** The generated folder; the first call runs the generator, which checks the result against the lock. */
    public static synchronized Path directory() {
        if (generated == null) {
            run(OUT);
            generated = OUT;
        }
        return generated;
    }

    /** Runs the generator into {@code out}; fails unless it exits 0 (the checksum matched the lock). */
    public static String run(Path out, String... extra) {
        try {
            List<String> command = new java.util.ArrayList<>(List.of("python3", SCRIPT.toString(), "--out",
                    out.toString()));
            command.addAll(List.of(extra));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("scripts/gen-sample-data.py failed:\n" + output);
            }
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException("python3 is needed to generate edition 2 of the sample data", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The lock's values: edition, seed, transactions, statements, merchants, sha256. */
    public static Map<String, String> lock() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : lines(LOCK)) {
            if (!line.startsWith("#") && line.contains("=")) {
                values.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        return values;
    }

    /** {@code accounts.csv}: slug, name, institution, type, last four, closed on (empty while open). */
    public static List<String[]> accounts() {
        return rows("accounts.csv");
    }

    /** {@code statements-manifest.csv}: file, account, period start and end, opening and closing balance. */
    public static List<String[]> manifest() {
        return rows("statements-manifest.csv");
    }

    /** {@code answer-key.csv}: file, account, date, description, amount, category, is_transfer, anomaly. */
    public static List<String[]> answerKey() {
        return rows("answer-key.csv");
    }

    /** {@code withheld.csv}: the descriptions that are never sent to a model on purpose. */
    public static List<String> withheld() {
        return rows("withheld.csv").stream().map(cells -> cells[0]).toList();
    }

    /**
     * The importer for the generated folder, its accounts named as the generator names them and the two closed ones
     * closed on their {@code closed_on}.
     */
    public static SampleDataImport importer(ImportTestSupport support, JsonMapper json) {
        List<SampleAccount> accounts = accounts().stream()
                .map(c -> new SampleAccount(c[0], c[1], c[2], AccountType.valueOf(c[3]), c[4],
                        c[5].isEmpty() ? null : LocalDate.parse(c[5]))).toList();
        return SampleDataImport.edition2(support, json, directory(), accounts);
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
