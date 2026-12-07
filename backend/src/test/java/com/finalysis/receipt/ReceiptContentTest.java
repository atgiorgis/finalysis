package com.finalysis.receipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.receipt.ReceiptContent.Cleaned;
import com.finalysis.support.ReceiptFiles;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What a receipt is and what is stored of it (docs/plans/phase-10.md §20.3): the kind comes from the bytes' structure;
 * an image's embedded metadata is gone from what is stored and its picture is not; a JPEG keeps its orientation; and
 * everything that is not a whole JPEG, PNG, HEIC or PDF is refused. Generated files only ({@link ReceiptFiles}).
 */
class ReceiptContentTest {

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static void refused(String what, byte[] bytes) {
        assertThatThrownBy(() -> ReceiptContent.inspect(bytes)).as(what)
                .isInstanceOfSatisfying(ReceiptException.class, e -> {
                    assertThat(e.problem()).isEqualTo(ReceiptException.Problem.UNSUPPORTED_TYPE);
                    assertThat(e.getMessage()).as("the message never quotes the file")
                            .doesNotContain(ReceiptFiles.CANARY).doesNotContain("<");
                });
    }

    // ------------------------------------------------------------------ JPEG

    @Test
    void aPhoneJpegLosesItsExifXmpIptcCommentAndTrailerAndKeepsItsPictureAndOrientation() {
        byte[] phone = ReceiptFiles.phoneJpeg();
        assertThat(text(phone)).contains(ReceiptFiles.CANARY).contains("Exif").contains("xmpmeta")
                .contains("Photoshop");

        Cleaned cleaned = ReceiptContent.inspect(phone);

        assertThat(cleaned.kind()).isEqualTo(ReceiptKind.JPEG);
        String stored = text(cleaned.bytes());
        assertThat(stored).doesNotContain(ReceiptFiles.CANARY).doesNotContain("GPS").doesNotContain("xmpmeta")
                .doesNotContain("Photoshop").doesNotContain("taken at").doesNotContain("TRAILING");
        assertThat(cleaned.bytes().length).isLessThan(phone.length);
        assertThat(ReceiptFiles.pixels(cleaned.bytes())).as("the picture is the same, bit for bit as decoded")
                .isEqualTo(ReceiptFiles.pixels(ReceiptFiles.plainJpeg()));
        assertThat(Arrays.copyOfRange(cleaned.bytes(), cleaned.bytes().length - 2, cleaned.bytes().length))
                .as("it ends at the end-of-image marker").containsExactly(0xFF, 0xD9);

        // the orientation, and only it, is back as a 34-byte EXIF segment
        int exif = stored.indexOf("Exif\0\0MM");
        assertThat(exif).isPositive();
        assertThat(stored.indexOf("Exif", exif + 1)).as("one EXIF segment").isEqualTo(-1);
        assertThat(cleaned.bytes()[exif - 1] & 0xFF).as("the segment's length").isEqualTo(34);
        assertThat(Arrays.copyOfRange(cleaned.bytes(), exif + 14, exif + 32)).as("one entry: Orientation, SHORT, 1")
                .containsExactly(0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, ReceiptFiles.ORIENTATION, 0, 0, 0, 0, 0, 0);
    }

    @Test
    void aJpegWithoutMetadataIsStoredAsItIsAndCleaningTwiceChangesNothing() {
        byte[] plain = ReceiptFiles.plainJpeg();

        byte[] once = ReceiptContent.inspect(plain).bytes();

        assertThat(once).as("nothing to remove, nothing added").isEqualTo(plain);
        byte[] cleaned = ReceiptContent.inspect(ReceiptFiles.phoneJpeg()).bytes();
        assertThat(ReceiptContent.inspect(cleaned).bytes()).isEqualTo(cleaned);
    }

    // ------------------------------------------------------------------ PNG

    @Test
    void aPngLosesItsTextExifAndTimeChunksAndItsTrailerAndKeepsItsPicture() {
        byte[] annotated = ReceiptFiles.annotatedPng();
        assertThat(text(annotated)).contains(ReceiptFiles.CANARY).contains("tEXt").contains("eXIf").contains("tIME");

        Cleaned cleaned = ReceiptContent.inspect(annotated);

        assertThat(cleaned.kind()).isEqualTo(ReceiptKind.PNG);
        assertThat(text(cleaned.bytes())).doesNotContain(ReceiptFiles.CANARY).doesNotContain("tEXt")
                .doesNotContain("eXIf").doesNotContain("tIME").doesNotContain("TRAILING");
        assertThat(cleaned.bytes()).as("what the encoder wrote, before the chunks were added")
                .isEqualTo(ReceiptFiles.plainPng());
        assertThat(ReceiptFiles.pixels(cleaned.bytes())).isEqualTo(ReceiptFiles.pixels(ReceiptFiles.plainPng()));
    }

    // ------------------------------------------------------------------ HEIC

    @Test
    void aHeicHasItsExifAndXmpItemsZeroedInPlaceAndNothingElseMoves() {
        byte[] heic = ReceiptFiles.heic();
        assertThat(text(heic)).contains(ReceiptFiles.CANARY).contains("xmpmeta");

        Cleaned cleaned = ReceiptContent.inspect(heic);

        assertThat(cleaned.kind()).isEqualTo(ReceiptKind.HEIC);
        assertThat(cleaned.bytes()).as("the same length: no offset moved").hasSameSizeAs(heic);
        String stored = text(cleaned.bytes());
        assertThat(stored).doesNotContain(ReceiptFiles.CANARY).doesNotContain("xmpmeta").doesNotContain("GPS");
        assertThat(stored).as("the picture's bytes are untouched").contains(ReceiptFiles.HEIC_PICTURE);
        int data = text(heic).indexOf(ReceiptFiles.HEIC_PICTURE);
        assertThat(Arrays.copyOfRange(cleaned.bytes(), 0, data + ReceiptFiles.HEIC_PICTURE.length()))
                .as("every box before the metadata's bytes is as it was")
                .isEqualTo(Arrays.copyOfRange(heic, 0, data + ReceiptFiles.HEIC_PICTURE.length()));
        for (int i = data + ReceiptFiles.HEIC_PICTURE.length(); i < heic.length; i++) {
            assertThat(cleaned.bytes()[i]).as("byte %d of the metadata", i).isZero();
        }
        assertThat(ReceiptContent.inspect(cleaned.bytes()).bytes()).isEqualTo(cleaned.bytes());
    }

    @Test
    void aHeicThatCannotBeFollowedIsRefusedAndNeverStoredUncleaned() {
        assertThatThrownBy(() -> ReceiptContent.inspect(ReceiptFiles.heic("heic", 1)))
                .as("old item entries don't say what an item is")
                .isInstanceOf(ReceiptException.class).hasMessageContaining("could not be removed");

        byte[] noMeta = ReceiptFiles.concat(ReceiptFiles.box("ftyp", ReceiptFiles.ascii("heic\0\0\0\0mif1")),
                ReceiptFiles.box("mdat", ReceiptFiles.ascii(ReceiptFiles.CANARY)));
        refused("a HEIC without a meta box", noMeta);

        byte[] outside = ReceiptFiles.heic();
        int iloc = text(outside).indexOf("iloc");
        outside[iloc + 4 + 8 + 6 + 14 + 6] = 0x7F; // the EXIF item's offset: far past the end of the file
        refused("an item located outside the file", outside);
    }

    // ------------------------------------------------------------------ PDF

    @Test
    void aPdfIsAcceptedByItsHeaderAndTrailerAndStoredUnchanged() {
        byte[] pdf = ReceiptFiles.pdf();

        Cleaned cleaned = ReceiptContent.inspect(pdf);

        assertThat(cleaned.kind()).isEqualTo(ReceiptKind.PDF);
        assertThat(cleaned.bytes()).isEqualTo(pdf);
    }

    // ------------------------------------------------------------------ refused

    @Test
    void everythingThatIsNotAWholeJpegPngHeicOrPdfIsRefused() {
        byte[] jpeg = ReceiptFiles.plainJpeg();
        byte[] png = ReceiptFiles.plainPng();
        byte[] badCrc = png.clone();
        badCrc[badCrc.length - 20] ^= 0x01; // inside the last chunks: a checksum no longer matches
        ByteArrayOutputStream noData = new ByteArrayOutputStream();
        noData.write(png, 0, 8 + 12 + 13);
        ReceiptFiles.chunk(noData, "IEND", new byte[0]);

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("plain text", "Lunch 12.50, paid by card".getBytes(StandardCharsets.UTF_8));
        files.put("a web page", "<!doctype html><html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8));
        files.put("an SVG", "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>".getBytes(StandardCharsets.UTF_8));
        files.put("a GIF", "GIF89a\1\0\1\0\0\0\0;".getBytes(StandardCharsets.ISO_8859_1));
        files.put("a ZIP", new byte[] {'P', 'K', 3, 4, 20, 0, 0, 0, 0, 0});
        files.put("a Windows program", "MZ\u0090\0\3\0\0\0".getBytes(StandardCharsets.ISO_8859_1));
        files.put("a shell script", "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8));
        files.put("an MP4", ReceiptFiles.concat(ReceiptFiles.box("ftyp", ReceiptFiles.ascii("isom\0\0\2\0isomiso2mp41")),
                ReceiptFiles.box("mdat", new byte[16])));
        files.put("an AVIF", ReceiptFiles.heic("avif", 2));
        files.put("a JPEG cut short", Arrays.copyOf(jpeg, jpeg.length / 2));
        files.put("a JPEG's first bytes and nothing else", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
        files.put("a PNG cut short", Arrays.copyOf(png, png.length - 10));
        files.put("a PNG whose checksum is wrong", badCrc);
        files.put("a PNG without image data", noData.toByteArray());
        files.put("a PDF header on a web page", "%PDF-1.4\n<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8));
        files.put("a web page with a JPEG's first bytes", ReceiptFiles.concat(new byte[] {(byte) 0xFF, (byte) 0xD8,
                (byte) 0xFF}, "<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)));
        files.put("one byte", new byte[] {0});
        files.put("nothing", new byte[0]);

        files.forEach(ReceiptContentTest::refused);
    }

    @Test
    void sizesAreSaidInWords() {
        assertThat(ByteText.of(0)).isEqualTo("0 bytes");
        assertThat(ByteText.of(1)).isEqualTo("1 byte");
        assertThat(ByteText.of(1023)).isEqualTo("1023 bytes");
        assertThat(ByteText.of(1024)).isEqualTo("1.0 KB");
        assertThat(ByteText.of(1_258_291)).isEqualTo("1.2 MB");
        assertThat(ByteText.of(10L * 1024 * 1024)).isEqualTo("10.0 MB");
        assertThat(ByteText.of(432_312_500_000L)).isEqualTo("402.6 GB");
    }
}
