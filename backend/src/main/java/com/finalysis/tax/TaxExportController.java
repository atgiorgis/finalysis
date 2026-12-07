package com.finalysis.tax;

import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The year's marked transactions as a download (docs/plans/phase-10.md §18.3). A read: nothing changes. */
@RestController
@RequestMapping("/api/tax")
public class TaxExportController {

    static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final TaxExportService export;

    public TaxExportController(TaxExportService export) {
        this.export = export;
    }

    /** {@code tax-deductible-<year>.csv}: the rows, then the totals per type. */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam int year) {
        byte[] body = export.csv(year).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("tax-deductible-" + year + ".csv").build().toString())
                .body(body);
    }
}
