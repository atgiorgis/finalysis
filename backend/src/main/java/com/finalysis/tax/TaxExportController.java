package com.finalysis.tax;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
    static final String ZIP = "application/zip";

    private final TaxExportService export;

    public TaxExportController(TaxExportService export) {
        this.export = export;
    }

    /**
     * {@code tax-deductible-<year>.csv}: the rows, then the totals per type. With {@code format=zip}
     * (docs/plans/phase-10.md §20.4), {@code tax-deductible-<year>.zip}: that CSV with a column naming each row's
     * receipt files, and a {@code receipts/} folder with the files.
     */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam int year, @RequestParam(defaultValue = "csv") String format,
                                         HttpServletResponse response) throws IOException {
        if (format.equals("zip")) {
            TaxExportService.Bundle bundle = export.bundle(year);
            response.setContentType(ZIP);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename("tax-deductible-" + year + ".zip").build().toString());
            response.setHeader("X-Content-Type-Options", "nosniff");
            try (ZipOutputStream zip = new ZipOutputStream(response.getOutputStream(), StandardCharsets.UTF_8)) {
                zip.putNextEntry(new ZipEntry("tax-deductible-" + year + ".csv"));
                zip.write(bundle.csv().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                for (TaxExportService.BundledFile file : bundle.files()) {
                    zip.putNextEntry(new ZipEntry(file.name()));
                    Files.copy(file.path(), zip);
                    zip.closeEntry();
                }
            }
            return null; // written above, one file at a time, so a year of receipts is never held in memory
        }
        if (!format.equals("csv")) {
            throw new InvalidRequestException(List.of(new InvalidField("format", "must be csv or zip")));
        }
        byte[] body = export.csv(year).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("tax-deductible-" + year + ".csv").build().toString())
                .body(body);
    }
}
