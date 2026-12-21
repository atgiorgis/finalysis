package com.finalysis.receipt;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Which reader and preview maker this computer gets (docs/plans/phase-10.md §25.3). With {@code reader=none} both
 * report themselves unavailable and no process is ever started.
 */
@Configuration(proxyBeanMethods = false)
class ReceiptTextConfiguration {

    @Bean
    ReceiptTextReader receiptTextReader(ReceiptTextProperties properties) {
        return properties.reader().equals("none") ? new MacVisionReader(ChildProcess.SYSTEM, false)
                : new MacVisionReader(ChildProcess.SYSTEM);
    }

    @Bean
    ReceiptPreviewMaker receiptPreviewMaker(ReceiptTextProperties properties) {
        return properties.reader().equals("none") ? new SipsPreviewMaker(ChildProcess.SYSTEM, false)
                : new SipsPreviewMaker(ChildProcess.SYSTEM);
    }
}
