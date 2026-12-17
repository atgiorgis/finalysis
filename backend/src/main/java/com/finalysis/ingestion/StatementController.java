package com.finalysis.ingestion;

import java.io.IOException;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Statement import (ING-01, ING-03, ING-04), import preview, statement detail, review and delete
 * (ING-07). An import answers 201 Created with the {@link ImportSummary}, or 202 Accepted with an
 * {@link UnparsedUploadResponse} and its {@code Location} for a PDF no layout parser recognized (ING-13).
 */
@RestController
public class StatementController {

    private final StatementImportService imports;

    public StatementController(StatementImportService imports) {
        this.imports = imports;
    }

    @PostMapping(path = "/api/accounts/{accountId}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> importStatement(
            @PathVariable long accountId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodStart,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodEnd,
            // Money as text such as "1234.56", parsed strictly (no exponents, at most two decimals).
            @RequestParam(required = false) String openingBalance,
            @RequestParam(required = false) String closingBalance) throws IOException {
        // Size first, before the bytes are copied; the multipart limit normally rejects larger files earlier.
        UploadCheck.checkSize(file.getSize());
        ImportOutcome outcome = imports.importStatement(new ImportRequest(accountId, file.getOriginalFilename(),
                file.getBytes(), periodStart, periodEnd, openingBalance, closingBalance));
        return switch (outcome) {
            case ImportOutcome.Imported(ImportSummary summary) -> {
                URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
                        .path("/api/statements/{id}").buildAndExpand(summary.statementId()).toUri();
                yield ResponseEntity.created(location).body(summary);
            }
            case ImportOutcome.Unparsed(UnparsedUploadResponse upload) -> {
                URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
                        .path("/api/unparsed-uploads/{id}").buildAndExpand(upload.id()).toUri();
                yield ResponseEntity.accepted().location(location).body(upload);
            }
        };
    }

    /** Reads the file as an import would and writes nothing; see {@link ImportPreview}. */
    @PostMapping(path = "/api/accounts/{accountId}/imports/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportPreview preview(@PathVariable long accountId, @RequestPart("file") MultipartFile file)
            throws IOException {
        UploadCheck.checkSize(file.getSize());
        return imports.preview(accountId, file.getOriginalFilename(), file.getBytes());
    }

    /**
     * What an import of the file would do, and into which account, for the batch import's list
     * (docs/plans/phase-10.md §22.2); writes nothing. Without {@code accountId} an account is suggested.
     */
    @PostMapping(path = "/api/imports/check", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportCheck check(@RequestPart("file") MultipartFile file,
                             @RequestParam(required = false) Long accountId) throws IOException {
        UploadCheck.checkSize(file.getSize());
        return imports.check(accountId, file.getOriginalFilename(), file.getBytes());
    }

    /** A batch's totals over the statements it imported, counted in SQL (docs/plans/phase-10.md §22.4). */
    @GetMapping("/api/statements/totals")
    public ImportTotals totals(@RequestParam List<Long> ids) {
        return imports.totals(ids);
    }

    /** The account's statements, newest period first; {@code status} filters (ING-07's queue comes in 3c). */
    @GetMapping("/api/accounts/{accountId}/statements")
    public List<StatementListItem> list(@PathVariable long accountId,
                                        @RequestParam(required = false) StatementStatus status) {
        return imports.list(accountId, status);
    }

    @GetMapping("/api/statements/{id}")
    public StatementResponse get(@PathVariable long id) {
        return imports.get(id);
    }

    /** Accepts a NEEDS_REVIEW statement: it leaves the review queue, status and warnings unchanged (ING-07). */
    @PostMapping("/api/statements/{id}/review")
    public StatementResponse review(@PathVariable long id) {
        return imports.review(id);
    }

    /**
     * Deletes a statement of any status with its rows and their transfer links, e.g. one imported into
     * the wrong account; the same file can then be imported again (ING-07). When its rows carry tax marks set one by
     * one or receipts, which a new import does not bring back, it answers 409 {@code confirmation-required} with the
     * counts and deletes nothing unless {@code confirmLoss=true} (docs/plans/phase-10.md §20.6).
     */
    @DeleteMapping("/api/statements/{id}")
    public StatementDeleteResponse delete(@PathVariable long id,
                                          @RequestParam(defaultValue = "false") boolean confirmLoss) {
        return imports.delete(id, confirmLoss);
    }
}
