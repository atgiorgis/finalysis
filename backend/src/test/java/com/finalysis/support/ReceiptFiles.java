package com.finalysis.support;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;

/**
 * Test receipts, generated here and never real documents (docs/plans/phase-10.md §20): a small picture of coloured
 * bars as JPEG and PNG, each with the metadata a phone or a scanner embeds (a made-up position, a comment, a
 * description), a HEIC-shaped file built box by box, and a minimal PDF. {@link #CANARY} is in every piece of metadata
 * a stored receipt must have lost.
 */
public final class ReceiptFiles {

    /** In every metadata block these files carry; a made-up position, no real place's. */
    public static final String CANARY = "GPS-CANARY 12.3456N 65.4321W";
    /** The EXIF orientation the JPEG carries: 6, a quarter turn. */
    public static final int ORIENTATION = 6;

    private ReceiptFiles() {
    }

    private static BufferedImage picture() {
        BufferedImage image = new BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        Color[] bars = {Color.WHITE, Color.RED, Color.GREEN, Color.BLUE, Color.BLACK, Color.YELLOW};
        for (int i = 0; i < bars.length; i++) {
            g.setColor(bars[i]);
            g.fillRect(i * 8, 0, 8, 32);
        }
        g.dispose();
        return image;
    }

    private static byte[] encode(String format) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(picture(), format, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The pixels of an image file, as ImageIO decodes it; null when it can't. */
    public static int[] pixels(byte[] image) {
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(image));
            return decoded == null ? null
                    : decoded.getRGB(0, 0, decoded.getWidth(), decoded.getHeight(), null, 0, decoded.getWidth());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ JPEG

    /** A JPEG as an encoder writes it: no EXIF, no comment. */
    public static byte[] plainJpeg() {
        return encode("jpg");
    }

    /**
     * A JPEG as a phone writes it: an EXIF segment with the orientation and the canary where the GPS block would be,
     * an XMP segment, a Photoshop/IPTC segment, a comment, and bytes after the end of the image.
     */
    public static byte[] phoneJpeg() {
        byte[] plain = plainJpeg();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(plain, 0, 2); // SOI
        segment(out, 0xE1, concat("Exif\0\0".getBytes(StandardCharsets.US_ASCII), tiffWithOrientation()));
        segment(out, 0xE1, ("http://ns.adobe.com/xap/1.0/\0<x:xmpmeta>" + CANARY + "</x:xmpmeta>")
                .getBytes(StandardCharsets.US_ASCII));
        segment(out, 0xED, ("Photoshop 3.0\0" + CANARY).getBytes(StandardCharsets.US_ASCII));
        segment(out, 0xFE, ("taken at " + CANARY).getBytes(StandardCharsets.US_ASCII));
        out.write(plain, 2, plain.length - 2);
        byte[] trailer = ("TRAILING " + CANARY).getBytes(StandardCharsets.US_ASCII);
        out.write(trailer, 0, trailer.length);
        return out.toByteArray();
    }

    /** Little-endian TIFF: one directory with the orientation, then the canary where its other blocks would be. */
    private static byte[] tiffWithOrientation() {
        byte[] head = {'I', 'I', 42, 0, 8, 0, 0, 0, 1, 0, 0x12, 0x01, 3, 0, 1, 0, 0, 0, ORIENTATION, 0, 0, 0,
                0, 0, 0, 0};
        return concat(head, CANARY.getBytes(StandardCharsets.US_ASCII));
    }

    private static void segment(ByteArrayOutputStream out, int marker, byte[] payload) {
        out.write(0xFF);
        out.write(marker);
        out.write((payload.length + 2) >> 8);
        out.write((payload.length + 2) & 0xFF);
        out.write(payload, 0, payload.length);
    }

    // ------------------------------------------------------------------ PNG

    public static byte[] plainPng() {
        return encode("png");
    }

    /** A PNG with a text chunk, an EXIF chunk and a time chunk before its image data, and bytes after its end. */
    public static byte[] annotatedPng() {
        byte[] plain = plainPng();
        int afterHeader = 8 + 12 + 13; // the signature and IHDR
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(plain, 0, afterHeader);
        chunk(out, "tEXt", ("Comment\0" + CANARY).getBytes(StandardCharsets.ISO_8859_1));
        chunk(out, "eXIf", concat(tiffWithOrientation(), new byte[0]));
        chunk(out, "tIME", new byte[] {7, (byte) 0xEA, 12, 7, 10, 30, 0});
        out.write(plain, afterHeader, plain.length - afterHeader);
        byte[] trailer = ("TRAILING " + CANARY).getBytes(StandardCharsets.US_ASCII);
        out.write(trailer, 0, trailer.length);
        return out.toByteArray();
    }

    /** One PNG chunk with its CRC. */
    public static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] name = type.getBytes(StandardCharsets.ISO_8859_1);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        writeInt(out, data.length);
        out.write(name, 0, 4);
        out.write(data, 0, data.length);
        writeInt(out, (int) crc.getValue());
    }

    // ------------------------------------------------------------------ HEIC

    /** What stands for the picture's coded bytes in {@link #heic}; a cleaned file still holds them. */
    public static final String HEIC_PICTURE = "HEVC-CODED-PICTURE-BYTES";

    /**
     * A file with a HEIC's boxes: {@code ftyp} (brand {@code heic}), {@code meta} with three items (the picture, an
     * EXIF block, an XMP block) and where each one's bytes are, then {@code mdat} with those bytes. No decoder would
     * draw it; it is what the cleaning code reads.
     */
    public static byte[] heic() {
        return heic("heic", 2);
    }

    /**
     * @param brand            the major brand
     * @param itemEntryVersion the {@code infe} version: 2 carries the item's type, 1 does not
     */
    public static byte[] heic(String brand, int itemEntryVersion) {
        byte[] picture = HEIC_PICTURE.getBytes(StandardCharsets.US_ASCII);
        byte[] exif = ("\0\0\0\6Exif\0\0" + CANARY).getBytes(StandardCharsets.ISO_8859_1);
        byte[] xmp = ("<x:xmpmeta>" + CANARY + "</x:xmpmeta>").getBytes(StandardCharsets.US_ASCII);

        byte[] ftyp = box("ftyp", concat(ascii(brand), new byte[] {0, 0, 0, 0}, ascii("mif1"), ascii(brand)));
        byte[] iinf = box("iinf", concat(new byte[] {0, 0, 0, 0, 0, 3},
                infe(itemEntryVersion, 1, "hvc1", ""), infe(itemEntryVersion, 2, "Exif", ""),
                infe(itemEntryVersion, 3, "mime", "application/rdf+xml\0")));
        // iloc version 0: 4-byte offsets and lengths, no base offset; the offsets are filled in below
        int ilocPayload = 4 + 2 + 2 + 3 * (2 + 2 + 2 + 8);
        int metaSize = 8 + 4 + iinf.length + 8 + ilocPayload;
        int data = ftyp.length + metaSize + 8;
        ByteArrayOutputStream iloc = new ByteArrayOutputStream();
        iloc.write(new byte[] {0, 0, 0, 0, 0x44, 0x00, 0, 3}, 0, 8);
        int at = data;
        for (byte[] item : new byte[][] {picture, exif, xmp}) {
            int id = item == picture ? 1 : item == exif ? 2 : 3;
            iloc.write(new byte[] {0, (byte) id, 0, 0, 0, 1}, 0, 6);
            writeInt(iloc, at);
            writeInt(iloc, item.length);
            at += item.length;
        }
        byte[] meta = box("meta", concat(new byte[] {0, 0, 0, 0}, iinf, box("iloc", iloc.toByteArray())));
        return concat(ftyp, meta, box("mdat", concat(picture, exif, xmp)));
    }

    private static byte[] infe(int version, int id, String type, String rest) {
        byte[] head = {(byte) version, 0, 0, 0, 0, (byte) id, 0, 0};
        return box("infe", version >= 2 ? concat(head, ascii(type), new byte[] {0}, ascii(rest))
                : concat(head, new byte[] {0, 0, 0}));
    }

    public static byte[] box(String type, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeInt(out, payload.length + 8);
        out.write(ascii(type), 0, 4);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ PDF and what is refused

    /** A one-page PDF's skeleton: the header, a few objects, the end-of-file marker. */
    public static byte[] pdf() {
        return ("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
                + "2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n"
                + "trailer\n<< /Root 1 0 R >>\nstartxref\n9\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write(value >>> 24);
        out.write(value >>> 16);
        out.write(value >>> 8);
        out.write(value);
    }

    // ------------------------------------------------------------------ printed text (step 10-19)

    /** The lines of a made-up shop's receipt: what the text recognition tests print and expect back. */
    public static final List<String> PRINTED = List.of("CORNER MARKET 0412", "2025-03-14 10:42", "OAT MILK 1L",
            "SOURDOUGH LOAF", "SUBTOTAL 23.78", "TOTAL 25.74", "THANK YOU");

    /** A white page, 900 by 1,200, with the lines printed in black, one under the other. */
    public static BufferedImage printed(List<String> lines) {
        BufferedImage image = new BufferedImage(900, 1200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 900, 1200);
        g.setColor(Color.BLACK);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 40));
        for (int i = 0; i < lines.size(); i++) {
            g.drawString(lines.get(i), 60, 140 + i * 80);
        }
        g.dispose();
        return image;
    }

    /** The same page turned a quarter turn clockwise: the pixels, with no orientation tag. */
    public static BufferedImage quarterTurn(BufferedImage image) {
        BufferedImage turned = new BufferedImage(image.getHeight(), image.getWidth(), BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                turned.setRGB(image.getHeight() - 1 - y, x, image.getRGB(x, y));
            }
        }
        return turned;
    }

    /** An image as a PNG ("png") or JPEG ("jpg") file's bytes. */
    public static byte[] file(BufferedImage image, String format) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, format, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
