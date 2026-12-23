package com.finalysis.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.support.DecemberDemoPack;
import com.finalysis.support.DecemberDemoPack.Receipt;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * The three receipts of the December 2026 demo pack (docs/plans/phase-10.md §27.4), drawn from the lines the pack's
 * generator wrote: two JPEG and one PNG, one of them turned a few degrees, each a file the app stores as it is.
 * Generated pictures, never real documents.
 *
 * <p>Run with {@code -Ddemo.receipts=write}, the test also writes the three files into
 * {@code sample-data/demo-december/receipts/} (git-ignored), where the demo attaches them from:
 * <pre>
 *   cd backend && ./mvnw test -Dtest=DecemberDemoReceiptsTest -Ddemo.receipts=write
 * </pre>
 * The text recognition is not started here: {@code MacVisionRecognitionTest} reads these pictures, on a Mac only.
 */
class DecemberDemoReceiptsTest {

    @Test
    void theThreeReceiptsAreDrawnAsFilesTheAppAccepts() throws Exception {
        List<Receipt> receipts = DecemberDemoPack.receipts();
        boolean write = "write".equals(System.getProperty("demo.receipts"));
        Path folder = DecemberDemoPack.OWNERS_FOLDER.resolve("receipts");

        assertThat(receipts).extracting(Receipt::fileName).containsExactly("electronics-receipt.jpg",
                "grocery-receipt.jpg", "pharmacy-receipt.png");
        for (Receipt receipt : receipts) {
            byte[] file = DecemberDemoPack.image(receipt);

            ReceiptContent.Cleaned stored = ReceiptContent.inspect(file);
            assertThat(stored.kind()).as(receipt.name())
                    .isEqualTo(receipt.format().equals("png") ? ReceiptKind.PNG : ReceiptKind.JPEG);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(stored.bytes()));
            assertThat(decoded.getWidth()).as(receipt.name()).isEqualTo(receipt.turnedDegrees() == 0 ? 900 : 1020);
            assertThat(decoded.getHeight()).isGreaterThan(decoded.getWidth() / 2);
            assertThat(file.length).as("well under the 10 MB a receipt may have").isLessThan(1_000_000);
            assertThat(ink(decoded)).as("%s has its lines printed on it", receipt.name()).isGreaterThan(5_000);
            if (write) {
                Files.createDirectories(folder);
                Files.write(folder.resolve(receipt.fileName()), file);
            }
        }
        if (write) {
            System.out.println("DecemberDemoReceiptsTest: three receipts written to " + folder.toAbsolutePath()
                    .normalize());
        }
    }

    /** The dark pixels of a picture: the printed lines. */
    private static int ink(BufferedImage image) {
        int dark = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                if (((rgb >> 16) & 0xff) + ((rgb >> 8) & 0xff) + (rgb & 0xff) < 200) {
                    dark++;
                }
            }
        }
        return dark;
    }
}
