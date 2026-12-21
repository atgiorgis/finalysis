package com.finalysis.transaction;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.finalysis.account.AccountType;
import com.finalysis.api.ApiMoney;
import com.finalysis.categorize.CategoryResponse;
import com.finalysis.categorize.CategorySource;
import com.finalysis.ingestion.SourceSection;
import com.finalysis.tax.TaxMarkSource;
import com.finalysis.tax.TaxType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * One txn as the transaction API shows it (docs/plans/phase-4.md §9.2): the transfer API's {@code TxnSummary}
 * fields, plus the merchant, the category and where it came from, and the transfer flags. Money is a string
 * ({@link ApiMoney}). The raw description and counterparty are the user's own data on a local API; logs and
 * problem responses never carry them (SEC-10), and the counterparty is never sent to a model.
 *
 * @param category         null while uncategorized
 * @param ruleId           the rule that set a {@code RULE} category; null otherwise
 * @param categorizedAt    when the current category was set; null while uncategorized
 * @param categoryModel    the model behind an {@code AI} category; null otherwise
 * @param categoryConfidence the model's confidence in an {@code AI} category, 0 to 1; null otherwise
 * @param categoryPromptVersion the prompt version behind an {@code AI} category; null otherwise
 * @param aiReviewReason   why the AI left an uncategorized txn for review ({@code LOW_CONFIDENCE},
 *                         {@code INVALID_ANSWER}); null otherwise
 * @param isTransfer       on a transfer link (kept by the V9 trigger)
 * @param transferExcluded the user said it is not a transfer
 * @param statement        the statement it was imported from, with its period (Phase 7, UI-04)
 * @param taxDeductible    the user marked it tax deductible (docs/plans/phase-10.md §18): their own judgment, never
 *                         the app's
 * @param taxType          the mark's type; null while unmarked
 * @param taxNote          the user's note on the mark; null without one. Local only: never sent to a model
 * @param taxSource        who set the mark or cleared it: the user on this txn, or their merchant rule; null when
 *                         nothing ever did
 * @param receiptCount     receipts attached to it (docs/plans/phase-10.md §20); the files are read through
 *                         {@code /receipts}
 * @param receiptLine      only in a list searched by receipt words (docs/plans/phase-10.md §26.4): the line of this
 *                         txn's receipt that matched, as read from it. For the user's screen: never logged, never
 *                         sent to a model, in no other response
 * @param sourceLine       the line it was imported from, as printed (DAT-07); null when the import kept none. Local
 *                         statement text, like {@code rawDescription}: never logged, never sent to a model
 */
public record TransactionResponse(long id, long accountId, String accountName, AccountType accountType,
                                  long statementId, LocalDate txnDate, LocalDate postDate,
                                  @ApiMoney BigDecimal amount, SourceSection sourceSection, String rawDescription,
                                  String merchant, String counterparty, CategoryResponse category,
                                  CategorySource categorySource, Long ruleId, OffsetDateTime categorizedAt,
                                  String categoryModel, BigDecimal categoryConfidence, String categoryPromptVersion,
                                  String aiReviewReason, boolean isTransfer, boolean transferExcluded,
                                  Statement statement, SourceLine sourceLine, boolean taxDeductible,
                                  TaxType taxType, String taxNote, TaxMarkSource taxSource,
                                  int receiptCount,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) String receiptLine) {

    /** The same transaction found by a receipt search, with the line that matched. */
    public TransactionResponse withReceiptLine(String line) {
        return new TransactionResponse(id, accountId, accountName, accountType, statementId, txnDate, postDate, amount,
                sourceSection, rawDescription, merchant, counterparty, category, categorySource, ruleId, categorizedAt,
                categoryModel, categoryConfidence, categoryPromptVersion, aiReviewReason, isTransfer, transferExcluded,
                statement, sourceLine, taxDeductible, taxType, taxNote, taxSource, receiptCount, line);
    }

    /** A statement by its id and period. */
    public record Statement(long id, LocalDate periodStart, LocalDate periodEnd) {
    }

    /**
     * @param number the line's number in the file, when the parser knows it
     * @param text   the line as printed
     */
    public record SourceLine(Integer number, String text) {

        static SourceLine of(Integer number, String text) {
            return number == null && text == null ? null : new SourceLine(number, text);
        }
    }
}
