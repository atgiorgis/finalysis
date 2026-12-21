package com.finalysis.receipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.receipt.ChildProcess.Outcome;
import com.finalysis.receipt.ReceiptTextReader.Failed;
import com.finalysis.receipt.ReceiptTextReader.NoText;
import com.finalysis.receipt.ReceiptTextReader.Reading;
import com.finalysis.receipt.ReceiptTextReader.Text;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The macOS reader without macOS (docs/plans/phase-10.md §25.5): the command it would run, what it accepts as a
 * path, how it reads each answer a process can give, and that nothing it read reaches a log. A stand-in for the
 * process on every platform; the real recognition is {@link MacVisionRecognitionTest}.
 */
@ExtendWith(OutputCaptureExtension.class)
class MacVisionReaderTest {

    private static final Path IMAGE = Path.of("/Volumes/vault/receipts/0123456789abcdef0123456789abcdef.jpg");
    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final String SECRET = "CORNER MARKET 0412";

    private final List<List<String>> commands = new ArrayList<>();
    private final List<Duration> limits = new ArrayList<>();

    private MacVisionReader answering(Outcome outcome) {
        return new MacVisionReader((command, limit, max) -> {
            commands.add(command);
            limits.add(limit);
            return outcome;
        }, true);
    }

    private static Outcome said(String json) {
        return new Outcome(false, 0, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theCommandIsFixedButForTheGeneratedPath() throws Exception {
        MacVisionReader reader = answering(said("{\"ok\":true,\"revision\":3,\"lines\":[]}"));

        reader.read(IMAGE, LIMIT);

        assertThat(commands).hasSize(1);
        List<String> command = commands.getFirst();
        assertThat(command).hasSize(6);
        assertThat(command.subList(0, 4)).containsExactly("/usr/bin/osascript", "-l", "JavaScript", "-e");
        assertThat(command.get(4)).as("the script shipped inside the app, whole")
                .isEqualTo(new String(getClass().getResourceAsStream("/receipt/read-text.js").readAllBytes(),
                        StandardCharsets.UTF_8))
                .contains("VNRecognizeTextRequest").contains("usesLanguageCorrection = false").contains("en-US");
        assertThat(command.get(5)).isEqualTo(IMAGE.toString());
        assertThat(limits).containsExactly(LIMIT);

        Path other = IMAGE.resolveSibling("ffffffffffffffffffffffffffffffff.heic");
        reader.read(other, LIMIT);
        assertThat(commands.get(1).subList(0, 5)).as("nothing but the path differs between two receipts")
                .isEqualTo(command.subList(0, 5));
        assertThat(commands.get(1).get(5)).isEqualTo(other.toString());
    }

    @Test
    void theScriptReadsOneFileWritesNothingAndMakesNoRequest() throws Exception {
        String script = new String(getClass().getResourceAsStream("/receipt/read-text.js").readAllBytes(),
                StandardCharsets.UTF_8);
        String code = script.lines().filter(line -> !line.strip().startsWith("//")).reduce("", (a, b) -> a + b + "\n");

        assertThat(code).doesNotContainIgnoringCase("http").doesNotContain("NSURLSession").doesNotContain("doShellScript")
                .doesNotContain("writeToFile").doesNotContain("NSFileManager").doesNotContain("NSLog")
                .doesNotContain("console.log").doesNotContain("Application(");
        assertThat(code).as("its one input is its one argument").contains("argv.length !== 1").contains("argv[0]");
    }

    @Test
    void aPathThatIsNotAGeneratedReceiptNameNeverReachesTheCommandLine() {
        MacVisionReader reader = answering(said("{\"ok\":true,\"lines\":[]}"));

        for (String name : List.of("IMG_4471.jpg", "0123456789abcdef0123456789abcdef.pdf",
                "0123456789abcdef0123456789abcdef.jpg; rm -rf x", "-e", "0123456789ABCDEF0123456789ABCDEF.jpg",
                "0123456789abcdef0123456789abcdef.heic.preview.jpg", "$(whoami).png")) {
            assertThatThrownBy(() -> reader.read(Path.of("/Volumes/vault/receipts").resolve(name), LIMIT))
                    .as(name).isInstanceOf(IllegalArgumentException.class).hasMessage("not a stored receipt image");
        }
        assertThatThrownBy(() -> reader.read(Path.of("0123456789abcdef0123456789abcdef.jpg"), LIMIT))
                .as("a relative path").isInstanceOf(IllegalArgumentException.class);
        assertThat(commands).as("no process was started").isEmpty();
    }

    @Test
    void theLinesComeBackInOrderWithTheReadersNameAndNoControlCharacters() throws Exception {
        Reading reading = answering(said("{\"ok\":true,\"revision\":3,\"lines\":[\"" + SECRET
                + "\",\"  TOTAL\\u0000 25.74 \",\"\",\"\\t\",\"THANK\\nYOU\"]}")).read(IMAGE, LIMIT);

        assertThat(reading).isInstanceOf(Text.class);
        Text text = (Text) reading;
        assertThat(text.lines()).containsExactly(SECRET, "TOTAL  25.74", "THANK YOU");
        assertThat(text.reader()).startsWith("macOS Vision, revision 3 (macOS ");
        assertThat(text.toString()).as("a reading printed by accident shows a count").isEqualTo("Text[3 lines]")
                .doesNotContain("CORNER");
    }

    @Test
    void anImageWithoutTextIsNoTextAndAnImageTheSystemCannotOpenIsAFailure() throws Exception {
        assertThat(answering(said("{\"ok\":true,\"revision\":3,\"lines\":[]}")).read(IMAGE, LIMIT))
                .isInstanceOf(NoText.class);
        assertThat(answering(said("{\"ok\":true,\"revision\":3,\"lines\":[\" \"]}")).read(IMAGE, LIMIT))
                .isInstanceOf(NoText.class);
        assertThat(answering(said("{\"ok\":false}")).read(IMAGE, LIMIT))
                .isEqualTo(new Failed(ReceiptTextReason.NOT_AN_IMAGE));
    }

    @Test
    void aRunOverItsTimeLimitACrashAndAnAnswerThatIsNotTheScriptsAreFailuresAndNothingReadIsLogged(
            CapturedOutput output) throws Exception {
        assertThat(answering(new Outcome(true, -1, new byte[0])).read(IMAGE, LIMIT))
                .isEqualTo(new Failed(ReceiptTextReason.TIMED_OUT));
        assertThat(answering(new Outcome(false, 139, SECRET.getBytes(StandardCharsets.UTF_8))).read(IMAGE, LIMIT))
                .isEqualTo(new Failed(ReceiptTextReason.READER_FAILED));
        for (String garbage : List.of(SECRET, "{\"ok\":true,\"lines\":[\"" + SECRET, "[\"" + SECRET + "\"]",
                "{\"lines\":[\"" + SECRET + "\"]}", "")) {
            assertThat(answering(said(garbage)).read(IMAGE, LIMIT)).as(garbage)
                    .isEqualTo(new Failed(ReceiptTextReason.READER_FAILED));
        }
        MacVisionReader unstartable = new MacVisionReader((command, limit, max) -> {
            throw new IOException("Cannot run program: " + SECRET);
        }, true);
        assertThat(unstartable.read(IMAGE, LIMIT)).isEqualTo(new Failed(ReceiptTextReason.READER_FAILED));
        answering(said("{\"ok\":true,\"revision\":3,\"lines\":[\"" + SECRET + "\"]}")).read(IMAGE, LIMIT);

        assertThat(output.getAll()).as("the failures were logged").contains("exit code 139")
                .contains("could not be understood").contains("java.io.IOException");
        assertThat(output.getAll()).as("nothing a process wrote, and no path").doesNotContain("CORNER")
                .doesNotContain("MARKET").doesNotContain("0123456789abcdef").doesNotContain("/Volumes");
        assertThat(new Outcome(false, 0, SECRET.getBytes(StandardCharsets.UTF_8)).toString())
                .isEqualTo("Outcome[timedOut=false, exitCode=0, 18 bytes]");
    }

    @Test
    void textLongerThanTheColumnIsCutAtAWholeLine() throws Exception {
        String line = "X".repeat(999);
        StringBuilder json = new StringBuilder("{\"ok\":true,\"revision\":3,\"lines\":[");
        for (int i = 0; i < 150; i++) {
            json.append(i == 0 ? "" : ",").append('"').append(line).append('"');
        }
        Text text = (Text) answering(said(json + "]}")).read(IMAGE, LIMIT);

        assertThat(text.lines()).hasSize(100).allMatch(line::equals);
        assertThat(String.join("\n", text.lines()).length()).isLessThanOrEqualTo(MacVisionReader.MAX_CHARACTERS);
    }

    @Test
    void whereThereIsNoMacTheReaderSaysSoAndThePreviewMakerToo() {
        assertThat(new MacVisionReader(ChildProcess.SYSTEM, false).available()).isFalse();
        assertThat(new SipsPreviewMaker(ChildProcess.SYSTEM, false).available()).isFalse();
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        assertThat(new MacVisionReader(ChildProcess.SYSTEM).available()).isEqualTo(mac);
        assertThat(new SipsPreviewMaker(ChildProcess.SYSTEM).available()).isEqualTo(mac);
    }

    // ------------------------------------------------------------------ the preview's command

    @Test
    void thePreviewCommandIsFixedButForTwoGeneratedPathsInOneFolder() throws Exception {
        List<List<String>> ran = new ArrayList<>();
        SipsPreviewMaker maker = new SipsPreviewMaker((command, limit, max) -> {
            ran.add(command);
            return new Outcome(false, 13, new byte[0]);
        }, true);
        Path heic = Path.of("/Volumes/vault/receipts/0123456789abcdef0123456789abcdef.heic");
        Path target = heic.resolveSibling(".0123456789abcdef0123456789abcdef.heic.preview.tmp");

        assertThat(maker.jpegFrom(heic, target, LIMIT)).as("exit code 13: no preview").isFalse();

        assertThat(ran).containsExactly(List.of("/usr/bin/sips", "-s", "format", "jpeg", "-s", "formatOptions", "85",
                heic.toString(), "--out", target.toString()));
        for (Path[] bad : new Path[][] {
                {heic.resolveSibling("IMG_1.heic"), target},
                {heic.resolveSibling("0123456789abcdef0123456789abcdef.jpg"), target},
                {heic, heic.resolveSibling("preview.jpg")},
                {heic, Path.of("/tmp/.0123456789abcdef0123456789abcdef.heic.preview.tmp")},
                {Path.of("0123456789abcdef0123456789abcdef.heic"), target}}) {
            assertThatThrownBy(() -> maker.jpegFrom(bad[0], bad[1], LIMIT)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(ran).hasSize(1);
    }

    // ------------------------------------------------------------------ the real process runner

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aProcessIsStoppedAtItsTimeLimitAndItsOutputIsReturnedNotPrinted(CapturedOutput output) throws Exception {
        long started = System.nanoTime();
        Outcome slow = ChildProcess.SYSTEM.run(List.of("/bin/sleep", "30"), Duration.ofMillis(300), 100);
        assertThat(slow.timedOut()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));

        Outcome echoed = ChildProcess.SYSTEM.run(List.of("/bin/sh", "-c", "echo " + SECRET.replace(' ', '_')
                + "; echo ON-STDERR-" + SECRET.replace(' ', '_') + " 1>&2; echo ${HOME:-no-environment}"),
                Duration.ofSeconds(20), 1000);
        assertThat(echoed.timedOut()).isFalse();
        assertThat(echoed.exitCode()).isZero();
        assertThat(new String(echoed.output(), StandardCharsets.UTF_8))
                .isEqualTo("CORNER_MARKET_0412\nno-environment\n");
        assertThat(output.getAll()).as("neither stream of the child reaches this process's output")
                .doesNotContain("CORNER_MARKET");

        Outcome capped = ChildProcess.SYSTEM.run(List.of("/bin/sh", "-c", "echo 0123456789"), Duration.ofSeconds(20), 4);
        assertThat(capped.output()).hasSize(4);
    }
}
