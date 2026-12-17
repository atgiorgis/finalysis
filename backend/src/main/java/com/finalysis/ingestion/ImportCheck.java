package com.finalysis.ingestion;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;

/**
 * What an import of a file would do, for the batch import's list ({@code POST /api/imports/check},
 * docs/plans/phase-10.md §22.2); nothing is written. Without an account in the request, {@code accountId} is the
 * suggested account and {@code matchedBy} says why; with one, it is that account. Ids, dates, counts and fixed
 * texts only: never a description, a file name or an account number (SEC-10).
 *
 * @param format           the parser that would read the file; {@code pdf} for a PDF no layout recognizes
 * @param accountId        the account suggested or checked; absent when none could be suggested
 * @param matchedBy        why the account was suggested; absent when it was sent, or none was suggested
 * @param periodStart      as the import into {@code accountId} would read it; without an account, as the file
 *                         states it, when it does
 * @param transactionCount rows the import would read
 * @param alreadyImported  the statement this same file already is; nothing else is then read
 * @param unrecognized     why a PDF would be held as an unparsed upload (ING-13)
 * @param problem          what the import into {@code accountId} would refuse
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ImportCheck(String format, Long accountId, AccountMatch matchedBy, LocalDate periodStart,
                          LocalDate periodEnd, Integer transactionCount, AlreadyImported alreadyImported,
                          UnparsedReason unrecognized, Problem problem) {

    public record AlreadyImported(long statementId, long accountId) {
    }

    /** A refusal as its problem response would carry it: the type's URN, its title and the detail. */
    public record Problem(String type, String title, String detail) {

        static Problem of(ImportRejectedException refusal) {
            return new Problem(refusal.getProblem().type().toString(), refusal.getProblem().title(),
                    refusal.getMessage());
        }
    }

    static ImportCheck alreadyImported(Statement statement) {
        return new ImportCheck(statement.getParser(), statement.getAccount().getId(), null, statement.getPeriodStart(),
                statement.getPeriodEnd(), null,
                new AlreadyImported(statement.getId(), statement.getAccount().getId()), null, null);
    }
}
