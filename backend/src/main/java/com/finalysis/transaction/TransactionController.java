package com.finalysis.transaction;

import com.finalysis.categorize.CategorySource;
import com.finalysis.tax.TaxType;
import com.finalysis.transfer.NotTransferResponse;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Listing txns, correcting their categories (CAT-04; docs/plans/phase-4.md §9.2), and marking one not a transfer
 * (ING-05; here since step 9d, same paths, because it also clears a Transfer-kind category), and the tax-deductible
 * mark (ACC-02, Phase 10 step 10-13a). User actions only: chatbot tools never call the corrections, "not a transfer"
 * or the mark (SEC-03).
 */
@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private final TransactionService transactions;

    public TransactionController(TransactionService transactions) {
        this.transactions = transactions;
    }

    /** Newest {@code txn_date} first, paged; see {@link TransactionFilter} for the filters. */
    @GetMapping
    public TransactionPage list(@RequestParam(required = false) Long accountId,
                                @RequestParam(required = false) Long statementId,
                                @RequestParam(required = false) Long categoryId,
                                @RequestParam(required = false) Boolean uncategorized,
                                @RequestParam(required = false) CategorySource source,
                                @RequestParam(required = false) Boolean isTransfer,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                @RequestParam(required = false) String merchant,
                                @RequestParam(defaultValue = "false") boolean noMerchant,
                                @RequestParam(required = false) Boolean taxDeductible,
                                @RequestParam(required = false) TaxType taxType,
                                @RequestParam(required = false) Boolean hasReceipt,
                                @RequestParam(required = false) String receiptWords,
                                @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "" + TransactionFilter.DEFAULT_SIZE) int size) {
        return transactions.list(new TransactionFilter(accountId, statementId, categoryId, uncategorized, source, isTransfer, from, to,
                merchant, noMerchant, taxDeductible, taxType, hasReceipt, receiptWords, page, size));
    }

    /**
     * The txns without a category, one row per merchant with its count and its first and last date, most txns first
     * (docs/plans/phase-10.md §16.1): the review list on years of data.
     */
    @GetMapping("/uncategorized-merchants")
    public UncategorizedMerchantsPage uncategorizedMerchants(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + TransactionFilter.DEFAULT_SIZE) int size) {
        return transactions.uncategorizedMerchants(page, size);
    }

    /**
     * Sets a category for every uncategorized txn of a merchant in one action: the correction of
     * {@code PUT /{id}/category} with {@code applyToMerchant}, once for each direction the merchant has uncategorized
     * txns in, so the rest follow by the merchant's rule, and future ones do.
     */
    @PutMapping("/merchant-category")
    public MerchantCategoryResponse correctMerchant(@Valid @RequestBody MerchantCategoryRequest request) {
        return transactions.correctMerchant(request);
    }

    @GetMapping("/{id:\\d+}")
    public TransactionResponse get(@PathVariable long id) {
        return transactions.get(id);
    }

    /** Sets a USER category; by default also upserts the merchant's correction rule (CAT-04). */
    @PutMapping("/{id:\\d+}/category")
    public CorrectionResponse correct(@PathVariable long id, @Valid @RequestBody CorrectCategoryRequest request) {
        return transactions.correct(id, request);
    }

    /**
     * Clears a USER category; the rules run for the txn now. Any other category is left as it is. With
     * {@code removeRule=true} it is a full undo: the merchant's correction rule is deleted too. Same body either way.
     */
    @DeleteMapping("/{id:\\d+}/category")
    public UndoResponse clearCorrection(@PathVariable long id,
                                        @RequestParam(defaultValue = "false") boolean removeRule) {
        return transactions.clearCorrection(id, removeRule);
    }

    /**
     * Marks the txn tax deductible, with a type and an optional note (ACC-02, docs/plans/phase-10.md §18.2): the
     * user's own judgment, on this txn only.
     */
    @PutMapping("/{id:\\d+}/tax-mark")
    public TransactionResponse markTaxDeductible(@PathVariable long id, @Valid @RequestBody TaxMarkRequest request) {
        return transactions.markTaxDeductible(id, request);
    }

    /** Removes the txn's tax mark; under a rule for its merchant it stays unmarked. */
    @DeleteMapping("/{id:\\d+}/tax-mark")
    public TransactionResponse unmarkTaxDeductible(@PathVariable long id) {
        return transactions.unmarkTaxDeductible(id);
    }

    /**
     * Marks every txn of a merchant tax deductible and makes the rule that marks its future ones: the merchant
     * action of {@code PUT /merchant-category}, for the mark.
     */
    @PutMapping("/merchant-tax-mark")
    public MerchantTaxMarkResponse markMerchantTaxDeductible(@Valid @RequestBody MerchantTaxMarkRequest request) {
        return transactions.markMerchantTaxDeductible(request);
    }

    /** The undo: deletes the merchant's rule and unmarks the txns it marked; ones marked one by one stay. */
    @DeleteMapping("/merchant-tax-mark")
    public MerchantTaxUnmarkResponse unmarkMerchantTaxDeductible(@RequestParam String merchant) {
        return transactions.unmarkMerchantTaxDeductible(merchant);
    }

    /**
     * Marks the txn not a transfer: removes its link (rejecting a MATCHED pair), excludes it from detection, and clears
     * a RULE or AI category of Transfer kind.
     */
    @PostMapping("/{id}/not-transfer")
    public NotTransferResponse markNotTransfer(@PathVariable long id) {
        return transactions.markNotTransfer(id);
    }

    /** Clears "not a transfer"; the txn is eligible again at the next detection run and rules pass. */
    @DeleteMapping("/{id}/not-transfer")
    public ResponseEntity<Void> undoNotTransfer(@PathVariable long id) {
        transactions.undoNotTransfer(id);
        return ResponseEntity.noContent().build();
    }
}
