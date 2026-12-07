package com.finalysis.receipt;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Decides what an uploaded receipt is, from its bytes alone, and returns the bytes to store
 * (docs/plans/phase-10.md §20.3, SEC-10). The file's name and the request's content type are never read here.
 *
 * <p>A kind is accepted by its structure, not only its first bytes: a JPEG's segments up to the end of its image
 * data, a PNG's chunks with their checksums, a HEIC's boxes, a PDF's header and trailer. Anything else is refused.
 *
 * <p>Images lose their embedded metadata on the way: where the photo was taken, the device, the time, comments,
 * thumbnails. The picture itself is never re-encoded, so nothing here can make it look different, with one thing
 * kept on purpose: a JPEG's orientation, written back as a segment that holds only that, so a phone photo still
 * shows upright. A HEIC the code cannot follow is refused, never stored uncleaned. A PDF is stored as it is.
 *
 * <p>Pure functions over a byte array of at most 10 MB; every read is bounds-checked, and a malformed file ends in a
 * refusal, never in an exception of another kind. Messages never quote the file.
 */
final class ReceiptContent {

    /** The kind and the bytes to store: cleaned for an image, unchanged for a PDF. */
    record Cleaned(ReceiptKind kind, byte[] bytes) {
    }

    private static final String NOT_SUPPORTED = "Receipts are JPEG, PNG or HEIC images, or PDFs. This file is none of those.";

    private ReceiptContent() {
    }

    /** @throws ReceiptException {@code UNSUPPORTED_TYPE} for anything that is not a whole JPEG, PNG, HEIC or PDF */
    static Cleaned inspect(byte[] bytes) {
        try {
            if (startsWith(bytes, 0, 0xFF, 0xD8, 0xFF)) {
                return new Cleaned(ReceiptKind.JPEG, jpeg(bytes));
            }
            if (startsWith(bytes, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
                return new Cleaned(ReceiptKind.PNG, png(bytes));
            }
            if (bytes.length >= 12 && startsWith(bytes, 4, 'f', 't', 'y', 'p')) {
                return new Cleaned(ReceiptKind.HEIC, heic(bytes));
            }
            if (startsWith(bytes, 0, '%', 'P', 'D', 'F', '-')) {
                return new Cleaned(ReceiptKind.PDF, pdf(bytes));
            }
        } catch (IndexOutOfBoundsException | ArithmeticException | NegativeArraySizeException e) {
            throw ReceiptException.unsupported("The file is damaged or cut short, so it was not stored.");
        }
        throw ReceiptException.unsupported(NOT_SUPPORTED);
    }

    // ------------------------------------------------------------------ JPEG

    private static final byte[] EXIF = "Exif\0\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ICC = "ICC_PROFILE\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ADOBE = "Adobe".getBytes(StandardCharsets.US_ASCII);

    /**
     * The JPEG without its metadata segments. Kept: the image's own tables, frames and scans; JFIF ({@code APP0});
     * an ICC profile ({@code APP2}); Adobe's colour marker ({@code APP14}). Dropped: every other {@code APPn} (EXIF
     * with its GPS block and thumbnail, XMP, IPTC, a second picture) and comments. Whatever follows the end-of-image
     * marker is dropped too: some phones append a video there.
     */
    private static byte[] jpeg(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        out.write(0xFF);
        out.write(0xD8);
        int orientation = 0;
        boolean orientationWritten = false;
        boolean frame = false;
        boolean scan = false;
        int at = 2;
        while (true) {
            if (u8(in, at) != 0xFF) {
                throw damaged();
            }
            while (u8(in, at) == 0xFF) { // fill bytes before a marker
                at++;
            }
            int marker = u8(in, at++);
            if (marker == 0xD9) { // end of image
                if (!frame || !scan) {
                    throw damaged();
                }
                out.write(0xFF);
                out.write(0xD9);
                return out.toByteArray();
            }
            if (marker == 0xD8 || marker == 0x00) {
                throw damaged();
            }
            if (marker >= 0xD0 && marker <= 0xD7 || marker == 0x01) { // stand-alone markers
                out.write(0xFF);
                out.write(marker);
                continue;
            }
            int length = u16(in, at);
            if (length < 2 || at + length > in.length) {
                throw damaged();
            }
            int payload = at + 2;
            int payloadLength = length - 2;
            boolean app = marker >= 0xE0 && marker <= 0xEF;
            boolean keep;
            if (marker == 0xE1 && matches(in, payload, payloadLength, EXIF)) {
                if (orientation == 0) {
                    orientation = exifOrientation(in, payload + EXIF.length, payloadLength - EXIF.length);
                }
                keep = false;
            } else if (marker == 0xE0) {
                keep = true;
            } else if (marker == 0xE2) {
                keep = matches(in, payload, payloadLength, ICC);
            } else if (marker == 0xEE) {
                keep = matches(in, payload, payloadLength, ADOBE);
            } else {
                keep = !app && marker != 0xFE; // FE is a comment
            }
            if (keep && marker != 0xE0 && !orientationWritten) {
                // after JFIF, before anything else that is kept: where a reader looks for it
                orientationWritten = true;
                writeOrientation(out, orientation);
            }
            if (keep) {
                out.write(0xFF);
                out.write(marker);
                out.write(in, at, length);
            }
            at += length;
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                frame = true;
            }
            if (marker == 0xDA) { // start of scan: entropy-coded data follows, up to the next real marker
                scan = true;
                if (!orientationWritten) {
                    throw damaged(); // a scan before any table or frame
                }
                int start = at;
                while (true) {
                    if (u8(in, at) != 0xFF) {
                        at++;
                        continue;
                    }
                    int next = u8(in, at + 1);
                    if (next == 0x00 || next >= 0xD0 && next <= 0xD7) { // a stuffed FF, or a restart marker
                        at += 2;
                    } else if (next == 0xFF) {
                        at++;
                    } else {
                        break;
                    }
                }
                out.write(in, start, at - start);
            }
        }
    }

    /** The orientation tag (1 to 8) of an EXIF block, or 0 when it has none or cannot be read. */
    private static int exifOrientation(byte[] in, int tiff, int length) {
        try {
            if (length < 14) {
                return 0;
            }
            boolean little;
            if (in[tiff] == 'I' && in[tiff + 1] == 'I') {
                little = true;
            } else if (in[tiff] == 'M' && in[tiff + 1] == 'M') {
                little = false;
            } else {
                return 0;
            }
            if (tiffU16(in, tiff + 2, little) != 42) {
                return 0;
            }
            long ifd = tiffU32(in, tiff + 4, little);
            if (ifd < 8 || ifd + 2 > length) {
                return 0;
            }
            int entries = tiffU16(in, tiff + (int) ifd, little);
            for (int i = 0; i < entries && i < 512; i++) {
                int entry = tiff + (int) ifd + 2 + i * 12;
                if (entry + 12 > tiff + length) {
                    return 0;
                }
                if (tiffU16(in, entry, little) == 0x0112 && tiffU16(in, entry + 2, little) == 3
                        && tiffU32(in, entry + 4, little) == 1) {
                    int value = tiffU16(in, entry + 8, little);
                    return value >= 1 && value <= 8 ? value : 0;
                }
            }
            return 0;
        } catch (IndexOutOfBoundsException e) {
            return 0;
        }
    }

    /** A new EXIF segment holding the orientation and nothing else; none for "upright" or unknown. */
    private static void writeOrientation(ByteArrayOutputStream out, int orientation) {
        if (orientation < 2) {
            return;
        }
        byte[] segment = {
                (byte) 0xFF, (byte) 0xE1, 0, 34,
                'E', 'x', 'i', 'f', 0, 0,
                'M', 'M', 0, 42, 0, 0, 0, 8, // big-endian TIFF, the first directory right after the header
                0, 1, // one entry
                0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, // Orientation, SHORT, count 1
                0, 0, 0, 0}; // no further directory
        out.write(segment, 0, segment.length);
    }

    // ------------------------------------------------------------------ PNG

    /** The chunks that make the picture and its colours; every other chunk is text, time, EXIF or unknown. */
    private static final Set<String> PNG_KEPT = Set.of("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB",
            "iCCP", "sBIT", "bKGD", "pHYs");

    /** The PNG with only the kept chunks, each checked against its CRC; anything after {@code IEND} is dropped. */
    private static byte[] png(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        out.write(in, 0, 8);
        int at = 8;
        boolean first = true;
        boolean data = false;
        while (true) {
            long length = u32(in, at);
            if (length > in.length - at - 12L) {
                throw damaged();
            }
            int size = (int) length;
            String type = new String(in, at + 4, 4, StandardCharsets.ISO_8859_1);
            CRC32 crc = new CRC32();
            crc.update(in, at + 4, 4 + size);
            if (crc.getValue() != u32(in, at + 8 + size)) {
                throw damaged();
            }
            if (first != type.equals("IHDR") || first && size != 13) {
                throw damaged();
            }
            first = false;
            if (PNG_KEPT.contains(type)) {
                out.write(in, at, 12 + size);
            }
            data |= type.equals("IDAT");
            at += 12 + size;
            if (type.equals("IEND")) {
                if (!data) {
                    throw damaged();
                }
                return out.toByteArray();
            }
        }
    }

    // ------------------------------------------------------------------ HEIC

    /** The brands of a HEVC-coded HEIF file. AVIF and other ISO media (MP4, MOV) carry none of them. */
    private static final Set<String> HEIC_BRANDS = Set.of("heic", "heix", "heim", "heis", "hevc", "hevx", "hevm",
            "hevs");
    /** Item types that are metadata: EXIF, and MIME or URI items (XMP is a MIME item). */
    private static final Set<String> HEIC_METADATA_ITEMS = Set.of("Exif", "mime", "uri ");

    private record Box(String type, long payload, long end) {
    }

    /**
     * The HEIC with its metadata items' bytes overwritten by zeros, in place: nothing moves, so every offset in the
     * file stays right, and the picture's own bytes are untouched. Where the items are comes from the file's own
     * {@code iinf} (what each item is) and {@code iloc} (where its bytes are) boxes. A file whose boxes can't be
     * followed (an old item entry without a type, bytes kept in another file, a length left open) is refused.
     */
    private static byte[] heic(byte[] in) {
        List<Box> top = boxes(in, 0, in.length);
        Box ftyp = top.getFirst();
        if (!ftyp.type().equals("ftyp") || ftyp.end() - ftyp.payload() < 8) {
            throw ReceiptException.unsupported(NOT_SUPPORTED);
        }
        boolean heic = HEIC_BRANDS.contains(fourCc(in, ftyp.payload()));
        for (long at = ftyp.payload() + 8; at + 4 <= ftyp.end(); at += 4) {
            heic |= HEIC_BRANDS.contains(fourCc(in, at));
        }
        if (!heic) {
            throw ReceiptException.unsupported(NOT_SUPPORTED);
        }
        Box meta = top.stream().filter(b -> b.type().equals("meta")).findFirst().orElseThrow(ReceiptContent::damaged);
        List<Box> inside = boxes(in, meta.payload() + 4, meta.end()); // a full box: version and flags first
        Box iinf = inside.stream().filter(b -> b.type().equals("iinf")).findFirst().orElse(null);
        Box iloc = inside.stream().filter(b -> b.type().equals("iloc")).findFirst().orElse(null);
        Box idat = inside.stream().filter(b -> b.type().equals("idat")).findFirst().orElse(null);
        if (iinf == null || iloc == null) {
            throw damaged();
        }
        Set<Long> metadata = heicMetadataItems(in, iinf);
        byte[] out = in.clone();
        if (metadata.isEmpty()) {
            return out;
        }
        heicZeroItems(in, out, iloc, idat, metadata);
        return out;
    }

    /** The ids of the items whose type is metadata. */
    private static Set<Long> heicMetadataItems(byte[] in, Box iinf) {
        int version = u8(in, iinf.payload());
        long at = iinf.payload() + 4;
        at += version == 0 ? 2 : 4; // the entry count; the boxes themselves are walked
        Set<Long> ids = new HashSet<>();
        for (Box entry : boxes(in, at, iinf.end())) {
            if (!entry.type().equals("infe")) {
                continue;
            }
            int entryVersion = u8(in, entry.payload());
            if (entryVersion < 2) {
                throw cannotClean(); // no item type: what the item is can't be told
            }
            long field = entry.payload() + 4;
            long id = entryVersion == 2 ? u16(in, field) : u32(in, field);
            field += (entryVersion == 2 ? 2 : 4) + 2; // the id, then the protection index
            if (HEIC_METADATA_ITEMS.contains(fourCc(in, field))) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** Overwrites every extent of the given items with zeros. */
    private static void heicZeroItems(byte[] in, byte[] out, Box iloc, Box idat, Set<Long> items) {
        int version = u8(in, iloc.payload());
        if (version > 2) {
            throw cannotClean();
        }
        long at = iloc.payload() + 4;
        int sizes = u8(in, at);
        int offsetSize = sizes >> 4;
        int lengthSize = sizes & 0x0F;
        int more = u8(in, at + 1);
        int baseOffsetSize = more >> 4;
        int indexSize = version == 0 ? 0 : more & 0x0F;
        at += 2;
        long count = version < 2 ? u16(in, at) : u32(in, at);
        at += version < 2 ? 2 : 4;
        Set<Long> found = new HashSet<>();
        for (long i = 0; i < count; i++) {
            long id = version < 2 ? u16(in, at) : u32(in, at);
            at += version < 2 ? 2 : 4;
            int method = 0;
            if (version > 0) {
                method = u16(in, at) & 0x0F;
                at += 2;
            }
            int dataReference = u16(in, at);
            at += 2;
            long base = sized(in, at, baseOffsetSize);
            at += baseOffsetSize;
            int extents = u16(in, at);
            at += 2;
            for (int e = 0; e < extents; e++) {
                at += indexSize;
                long offset = sized(in, at, offsetSize);
                at += offsetSize;
                long length = sized(in, at, lengthSize);
                at += lengthSize;
                if (!items.contains(id)) {
                    continue;
                }
                if (dataReference != 0 || method > 1 || length == 0 || method == 1 && idat == null) {
                    throw cannotClean(); // in another file, built from other items, or of an open length
                }
                long start = Math.addExact(Math.addExact(base, offset), method == 1 ? idat.payload() : 0);
                long limit = method == 1 ? idat.end() : in.length;
                if (start < 0 || Math.addExact(start, length) > limit) {
                    throw damaged();
                }
                java.util.Arrays.fill(out, (int) start, (int) (start + length), (byte) 0);
            }
            if (items.contains(id)) {
                found.add(id);
            }
        }
        if (!found.equals(items)) {
            throw cannotClean(); // a metadata item with no location: its bytes can't be found
        }
    }

    /** The boxes from {@code from} to {@code end}, each wholly inside. */
    private static List<Box> boxes(byte[] in, long from, long end) {
        List<Box> boxes = new ArrayList<>();
        long at = from;
        while (at < end) {
            if (at + 8 > end) {
                throw damaged();
            }
            long size = u32(in, at);
            String type = fourCc(in, at + 4);
            long header = 8;
            if (size == 1) {
                size = u64(in, at + 8);
                header = 16;
            } else if (size == 0) {
                size = end - at;
            }
            if (size < header || size > end - at) {
                throw damaged();
            }
            boxes.add(new Box(type, at + header, at + size));
            at += size;
            if (boxes.size() > 10_000) {
                throw damaged();
            }
        }
        if (boxes.isEmpty()) {
            throw damaged();
        }
        return boxes;
    }

    // ------------------------------------------------------------------ PDF

    /** A PDF by its header and its end-of-file marker in the last kilobyte; stored unchanged. */
    private static byte[] pdf(byte[] in) {
        byte[] marker = "%%EOF".getBytes(StandardCharsets.US_ASCII);
        for (int at = in.length - marker.length; at >= Math.max(8, in.length - 1024); at--) {
            if (matches(in, at, marker.length, marker)) {
                return in;
            }
        }
        throw damaged();
    }

    // ------------------------------------------------------------------ bytes

    private static ReceiptException damaged() {
        return ReceiptException.unsupported("The file is damaged or cut short, so it was not stored.");
    }

    private static ReceiptException cannotClean() {
        return ReceiptException.unsupported("This HEIC file's embedded details could not be removed, so it was not "
                + "stored. Save it as a JPEG and attach that.");
    }

    private static boolean startsWith(byte[] in, int at, int... prefix) {
        if (in.length < at + prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((in[at + i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(byte[] in, int at, int available, byte[] prefix) {
        if (available < prefix.length || at + prefix.length > in.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (in[at + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static int u8(byte[] in, long at) {
        return in[Math.toIntExact(at)] & 0xFF;
    }

    private static int u16(byte[] in, long at) {
        return u8(in, at) << 8 | u8(in, at + 1);
    }

    private static long u32(byte[] in, long at) {
        return (long) u16(in, at) << 16 | u16(in, at + 2);
    }

    private static long u64(byte[] in, long at) {
        long high = u32(in, at);
        if (high > Integer.MAX_VALUE) {
            throw damaged();
        }
        return high << 32 | u32(in, at + 4);
    }

    /** An unsigned field of 0, 4 or 8 bytes, as {@code iloc} declares its own widths. */
    private static long sized(byte[] in, long at, int size) {
        return switch (size) {
            case 0 -> 0;
            case 4 -> u32(in, at);
            case 8 -> u64(in, at);
            default -> throw cannotClean();
        };
    }

    private static String fourCc(byte[] in, long at) {
        int start = Math.toIntExact(at);
        if (start + 4 > in.length) {
            throw damaged();
        }
        return new String(in, start, 4, StandardCharsets.ISO_8859_1);
    }

    private static int tiffU16(byte[] in, int at, boolean little) {
        int a = in[at] & 0xFF;
        int b = in[at + 1] & 0xFF;
        return little ? b << 8 | a : a << 8 | b;
    }

    private static long tiffU32(byte[] in, int at, boolean little) {
        long low = tiffU16(in, little ? at : at + 2, little);
        long high = tiffU16(in, little ? at + 2 : at, little);
        return high << 16 | low;
    }
}
