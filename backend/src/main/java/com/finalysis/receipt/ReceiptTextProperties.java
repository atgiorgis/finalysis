package com.finalysis.receipt;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Receipt text settings ({@code finalysis.receipts.text}, docs/plans/phase-10.md §25.3).
 *
 * @param reader                {@code auto}: macOS's text recognition where there is a Mac, none elsewhere;
 *                              {@code none}: receipts are never read
 * @param timeoutSeconds        how long one reading may take. The first after the system has been idle loads its
 *                              model and took about 10 seconds on a 2019 Intel Mac; later ones 1 to 2. 60 by default
 * @param previewTimeoutSeconds how long making a HEIC's preview may take
 * @param pauseMillis           the pause between two receipts, so a long backlog doesn't hold a processor
 */
@ConfigurationProperties("finalysis.receipts.text")
public record ReceiptTextProperties(@DefaultValue("auto") String reader, @DefaultValue("60") int timeoutSeconds,
                                    @DefaultValue("30") int previewTimeoutSeconds,
                                    @DefaultValue("250") long pauseMillis) {

    public ReceiptTextProperties {
        if (!reader.equals("auto") && !reader.equals("none")) {
            throw new IllegalArgumentException("finalysis.receipts.text.reader is auto or none");
        }
        if (timeoutSeconds < 1 || previewTimeoutSeconds < 1 || pauseMillis < 0) {
            throw new IllegalArgumentException("finalysis.receipts.text: the time limits are at least a second");
        }
    }

    Duration timeout() {
        return Duration.ofSeconds(timeoutSeconds);
    }

    Duration previewTimeout() {
        return Duration.ofSeconds(previewTimeoutSeconds);
    }
}
