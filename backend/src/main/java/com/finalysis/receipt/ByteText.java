package com.finalysis.receipt;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A size in bytes as a person reads it ("412.3 MB"), computed here so the frontend formats nothing: binary units,
 * one decimal from KB up, whole bytes below.
 */
final class ByteText {

    private static final String[] UNITS = {"KB", "MB", "GB", "TB"};

    private ByteText() {
    }

    static String of(long bytes) {
        if (bytes < 1024) {
            return bytes == 1 ? "1 byte" : bytes + " bytes";
        }
        BigDecimal value = BigDecimal.valueOf(bytes);
        BigDecimal step = BigDecimal.valueOf(1024);
        int unit = -1;
        while (value.compareTo(step) >= 0 && unit < UNITS.length - 1) {
            value = value.divide(step, 6, RoundingMode.HALF_EVEN);
            unit++;
        }
        return value.setScale(1, RoundingMode.HALF_EVEN).toPlainString() + " " + UNITS[unit];
    }
}
