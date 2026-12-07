package com.finalysis.receipt;

import org.springframework.http.HttpStatus;

/** A receipt request the app refuses. The message is one plain sentence and never quotes a file's name or bytes. */
public class ReceiptException extends RuntimeException {

    /** Why, with the status and the problem type's last part. */
    public enum Problem {
        UNSUPPORTED_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported-receipt", "Not a receipt file"),
        TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "payload-too-large", "File too large"),
        TOO_MANY(HttpStatus.CONFLICT, "too-many-receipts", "Too many receipts"),
        NO_ROOM(HttpStatus.INSUFFICIENT_STORAGE, "vault-full", "Not enough room in the vault"),
        NO_VAULT(HttpStatus.CONFLICT, "no-vault", "The vault is off"),
        FILE_MISSING(HttpStatus.NOT_FOUND, "receipt-file-missing", "The receipt's file is missing");

        private final HttpStatus status;
        private final String type;
        private final String title;

        Problem(HttpStatus status, String type, String title) {
            this.status = status;
            this.type = type;
            this.title = title;
        }

        public HttpStatus status() {
            return status;
        }

        public String type() {
            return type;
        }

        public String title() {
            return title;
        }
    }

    private final Problem problem;

    public ReceiptException(Problem problem, String message) {
        super(message, null, false, false);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }

    static ReceiptException unsupported(String detail) {
        return new ReceiptException(Problem.UNSUPPORTED_TYPE, detail);
    }
}
