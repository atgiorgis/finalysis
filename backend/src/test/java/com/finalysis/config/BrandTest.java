package com.finalysis.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The product's name (Phase 10 step 10-7, UI-09) is written in one class, {@link Brand}. No other class under
 * {@code src/main/java} has it in a string, so a message the API returns can't keep an old name. Comments, class names
 * ({@code FinalysisApplication}) and the lowercase {@code finalysis} of packages and config keys are not the display
 * name and are left alone; so are resources (the vault's folder, Corgi's prompt).
 */
class BrandTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Path BRAND = MAIN.resolve("com/finalysis/config/Brand.java");
    private static final String IN_A_STRING = "(?:[^\"\\\\]|\\\\.)*";
    private static final Pattern NAME_IN_A_STRING =
            Pattern.compile("\"" + IN_A_STRING + "Finalysis" + IN_A_STRING + "\"");

    @Test
    void theFullNameIsTheShortNameAndOneMoreWord() {
        assertThat(Brand.SHORT_NAME).isEqualTo("Finalysis");
        assertThat(Brand.PRODUCT_NAME).isEqualTo("Finalysis Ledger").startsWith(Brand.SHORT_NAME + " ");
    }

    @Test
    void noOtherClassWritesTheNameInAString() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java") && !f.equals(BRAND)).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (namesTheProduct(lines.get(i))) {
                        found.add(MAIN.relativize(file) + ":" + (i + 1) + ": " + lines.get(i).strip());
                    }
                }
            }
        }
        assertThat(found).isEmpty();
    }

    @Test
    void theGuardFindsTheNameInAStringAndLeavesCommentsAndCodeAlone() {
        assertThat(namesTheProduct("return \"Finalysis needs PostgreSQL 17\";")).isTrue();
        assertThat(namesTheProduct("+ \"backup; Finalysis never makes a new vault\"")).isTrue();
        assertThat(namesTheProduct(" * Finalysis keeps its data in \"the vault\".")).isFalse();
        assertThat(namesTheProduct("// \"Finalysis\" is the short name")).isFalse();
        assertThat(namesTheProduct("SpringApplication.run(FinalysisApplication.class, args);")).isFalse();
        assertThat(namesTheProduct("return Brand.SHORT_NAME + \" needs PostgreSQL 17\";")).isFalse();
        assertThat(namesTheProduct("@ConfigurationProperties(\"finalysis.vault\")")).isFalse();
    }

    private static boolean namesTheProduct(String line) {
        String code = line.strip();
        if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) {
            return false;
        }
        return NAME_IN_A_STRING.matcher(line).find();
    }
}
