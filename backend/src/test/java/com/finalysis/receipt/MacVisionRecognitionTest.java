package com.finalysis.receipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.finalysis.receipt.ReceiptTextReader.Failed;
import com.finalysis.receipt.ReceiptTextReader.NoText;
import com.finalysis.receipt.ReceiptTextReader.Reading;
import com.finalysis.receipt.ReceiptTextReader.Text;
import com.finalysis.support.DecemberDemoPack;
import com.finalysis.support.ReceiptFiles;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The real recognition, on a Mac only (docs/plans/phase-10.md §25.5): the reader as the app builds it, starting
 * {@code osascript}, on images generated here with known printed text ({@link ReceiptFiles#PRINTED}; never a real
 * receipt). Upright as PNG and JPEG, turned a quarter turn, as a HEIC, a blank page, and a file that is no image.
 * Skipped on every other system. Prints how long each reading took.
 */
@EnabledOnOs(OS.MAC)
class MacVisionRecognitionTest {

    private static final Duration LIMIT = Duration.ofSeconds(90);

    private final MacVisionReader reader = new MacVisionReader(ChildProcess.SYSTEM);
    private final SipsPreviewMaker sips = new SipsPreviewMaker(ChildProcess.SYSTEM);

    @TempDir
    Path folder;

    private Path stored(String hexDigit, String extension, byte[] bytes) throws Exception {
        return Files.write(folder.toAbsolutePath().resolve(hexDigit.repeat(32) + "." + extension), bytes);
    }

    private Reading timed(String what, Path image) throws Exception {
        long started = System.nanoTime();
        Reading reading = reader.read(image, LIMIT);
        System.out.printf("MacVisionRecognitionTest: %s read in %d ms: %s%n", what,
                (System.nanoTime() - started) / 1_000_000,
                reading instanceof Text text ? text.lines() : reading);
        return reading;
    }

    private static List<String> lines(Reading reading) {
        assertThat(reading).isInstanceOf(Text.class);
        return ((Text) reading).lines();
    }

    @Test
    void printedTextIsReadFromAPngAndAJpeg() throws Exception {
        BufferedImage page = ReceiptFiles.printed(ReceiptFiles.PRINTED);

        Reading png = timed("PNG", stored("a", "png", ReceiptFiles.file(page, "png")));
        Reading jpeg = timed("JPEG", stored("b", "jpg", ReceiptFiles.file(page, "jpg")));

        assertThat(lines(png)).containsExactlyElementsOf(ReceiptFiles.PRINTED);
        assertThat(lines(jpeg)).containsExactlyElementsOf(ReceiptFiles.PRINTED);
        assertThat(((Text) png).reader()).matches("macOS Vision, revision \\d+ \\(macOS [0-9.]+\\)");
    }

    @Test
    void aPageTurnedAQuarterTurnIsRead() throws Exception {
        BufferedImage turned = ReceiptFiles.quarterTurn(ReceiptFiles.printed(ReceiptFiles.PRINTED));
        assertThat(turned.getWidth()).isEqualTo(1200);

        Reading reading = timed("PNG turned 90 degrees", stored("c", "png", ReceiptFiles.file(turned, "png")));

        assertThat(lines(reading)).containsExactlyInAnyOrderElementsOf(ReceiptFiles.PRINTED);
    }

    @Test
    void aHeicIsReadAndItsPreviewIsAJpegOfTheSamePage() throws Exception {
        // macOS makes the HEIC: Java can't write one. Where its encoder isn't available the test is skipped.
        Path png = Files.write(folder.resolve("page.png"),
                ReceiptFiles.file(ReceiptFiles.printed(ReceiptFiles.PRINTED), "png"));
        Path heic = folder.toAbsolutePath().resolve("d".repeat(32) + ".heic");
        ChildProcess.Outcome encoded = ChildProcess.SYSTEM.run(List.of("/usr/bin/sips", "-s", "format", "heic",
                png.toAbsolutePath().toString(), "--out", heic.toString()), LIMIT, 0);
        assumeTrue(encoded.exitCode() == 0 && Files.isRegularFile(heic), "this Mac could not encode a HEIC");
        assertThat(ReceiptContent.inspect(Files.readAllBytes(heic)).kind()).isEqualTo(ReceiptKind.HEIC);

        Reading reading = timed("HEIC", heic);
        assertThat(lines(reading)).containsExactlyElementsOf(ReceiptFiles.PRINTED);

        Path target = heic.resolveSibling("." + heic.getFileName() + ".preview.tmp");
        long started = System.nanoTime();
        assertThat(sips.jpegFrom(heic, target, LIMIT)).isTrue();
        System.out.printf("MacVisionRecognitionTest: HEIC preview made in %d ms%n",
                (System.nanoTime() - started) / 1_000_000);
        ReceiptContent.Cleaned preview = ReceiptContent.inspect(Files.readAllBytes(target));
        assertThat(preview.kind()).isEqualTo(ReceiptKind.JPEG);
        BufferedImage decoded = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(preview.bytes()));
        assertThat(decoded.getWidth()).isEqualTo(900);
        assertThat(decoded.getHeight()).isEqualTo(1200);
        assertThat(lines(timed("the HEIC's JPEG preview", Files.write(
                folder.toAbsolutePath().resolve("e".repeat(32) + ".jpg"), preview.bytes()))))
                .containsExactlyElementsOf(ReceiptFiles.PRINTED);
    }

    /**
     * The three receipts of the December 2026 demo pack (docs/plans/phase-10.md §27.4), as
     * {@code DecemberDemoReceiptsTest} draws them: each is read, the one turned three degrees too, with the lines
     * the demo searches for.
     */
    @Test
    void theDecemberDemoReceiptsAreRead() throws Exception {
        String hex = "234";
        for (DecemberDemoPack.Receipt receipt : DecemberDemoPack.receipts()) {
            String digit = hex.substring(DecemberDemoPack.receipts().indexOf(receipt)).substring(0, 1);
            Reading reading = timed("the demo's " + receipt.fileName(),
                    stored(digit, receipt.format(), DecemberDemoPack.image(receipt)));

            String read = String.join("\n", lines(reading));
            String total = receipt.amount().substring(1);
            assertThat(read).as(receipt.name()).contains(receipt.lines().getFirst()).contains(total);
            List<String> named = receipt.lines().stream().filter(line -> line.matches("[A-Z].* [0-9]+\\.[0-9]{2}"))
                    .map(line -> line.substring(0, line.lastIndexOf("  ")).strip()).filter(n -> n.contains(" "))
                    .toList();
            assertThat(named).as("%s: its items and totals by name", receipt.name()).isNotEmpty()
                    .allSatisfy(name -> assertThat(read).contains(name));
        }
        assertThat(String.join("\n", lines(reader.read(stored("5", "jpg",
                DecemberDemoPack.image(DecemberDemoPack.receipts().getFirst())), LIMIT)))).contains("MODEL PX-55Q8A");
    }

    @Test
    void aBlankPageHasNoTextAndAFileThatIsNoImageIsAFailureNotACrash() throws Exception {
        Reading blank = timed("a blank page", stored("f", "png",
                ReceiptFiles.file(ReceiptFiles.printed(List.of()), "png")));
        Reading notAnImage = timed("a file that is no image", stored("0", "png", ReceiptFiles.ascii("not an image")));
        Reading missing = timed("a missing file", folder.toAbsolutePath().resolve("1".repeat(32) + ".png"));

        assertThat(blank).isInstanceOf(NoText.class);
        assertThat(notAnImage).isEqualTo(new Failed(ReceiptTextReason.NOT_AN_IMAGE));
        assertThat(missing).isEqualTo(new Failed(ReceiptTextReason.NOT_AN_IMAGE));
    }
}
