package com.finalysis.receipt;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Receipts over the API (docs/plans/phase-10.md §20.2, §20.3). Every path is under its transaction's, so the gates
 * that guard a transaction guard its receipts: 423 while the vault is locked, the login for a phone. User actions
 * only; no chatbot tool reads or writes a receipt.
 *
 * <p>A file is served as what its stored kind says and nothing else: one of four fixed content types, always an
 * attachment with a generated name, with {@code nosniff} and a policy that lets the response load and run nothing.
 * The app's viewer draws an image from it in an {@code <img>}; opened directly, the browser saves it.
 */
@RestController
public class ReceiptController {

    private final ReceiptService receipts;

    ReceiptController(ReceiptService receipts) {
        this.receipts = receipts;
    }

    /** Attaches one file (multipart {@code file}). The part's own content type and name decide nothing. */
    @PostMapping(path = "/api/transactions/{txnId:\\d+}/receipts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ReceiptResponse> attach(@PathVariable long txnId, @RequestPart("file") MultipartFile file)
            throws IOException {
        if (file.getSize() > ReceiptService.MAX_BYTES) {
            throw new ReceiptException(ReceiptException.Problem.TOO_LARGE, "A receipt can be at most 10 MB.");
        }
        ReceiptResponse receipt = receipts.attach(txnId, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.created(URI.create("/api/transactions/" + txnId + "/receipts/" + receipt.id()))
                .body(receipt);
    }

    @GetMapping("/api/transactions/{txnId:\\d+}/receipts")
    public List<ReceiptResponse> list(@PathVariable long txnId) {
        return receipts.list(txnId);
    }

    @GetMapping("/api/transactions/{txnId:\\d+}/receipts/{id:\\d+}/file")
    public ResponseEntity<byte[]> file(@PathVariable long txnId, @PathVariable long id) {
        ReceiptService.StoredFile file = receipts.file(txnId, id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.kind().contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.downloadName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .body(file.bytes());
    }

    @DeleteMapping("/api/transactions/{txnId:\\d+}/receipts/{id:\\d+}")
    public ResponseEntity<Void> delete(@PathVariable long txnId, @PathVariable long id) {
        receipts.delete(txnId, id);
        return ResponseEntity.noContent().build();
    }

    /** Room in the vault and what the receipts take of it, for Settings. */
    @GetMapping("/api/receipts/storage")
    public ReceiptStorageResponse storage() {
        return receipts.storage();
    }

    @ExceptionHandler(ReceiptException.class)
    ResponseEntity<ProblemDetail> refused(ReceiptException ex) {
        HttpStatus status = ex.problem().status();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problem.setType(URI.create("urn:finalysis:problem:" + ex.problem().type()));
        problem.setTitle(ex.problem().title());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
}
