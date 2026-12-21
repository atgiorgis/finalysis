package com.finalysis.transaction;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import com.finalysis.api.NotFoundException;
import com.finalysis.categorize.CategorizationLock;
import com.finalysis.categorize.CategorizationService;
import com.finalysis.categorize.CorrectionService;
import com.finalysis.categorize.CorrectionService.Correction;
import com.finalysis.categorize.CorrectionService.Undo;
import com.finalysis.receipt.ReceiptSearch;
import com.finalysis.tax.TaxMarkService;
import com.finalysis.transfer.NotTransferResponse;
import com.finalysis.transfer.TransferLock;
import com.finalysis.transfer.TransferService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transaction API (docs/plans/phase-4.md §9.2): reads here, corrections through {@link CorrectionService},
 * which owns the category columns. Each correction and the txn it returns are one transaction, so the
 * response shows what was committed. The tax-deductible mark goes through {@link TaxMarkService}, which owns its
 * columns the same way.
 *
 * <p>"Not a transfer" (ING-05) is here because it touches both features: {@link TransferService} removes the link and
 * sets the exclusion, then {@link CategorizationService} re-runs the rules for the txn, which clear a RULE or AI
 * category of Transfer kind (step 9d notes). The transfer package depends on no categorization class, so this
 * package, which already calls both, joins them in one transaction. It is the only place both advisory locks are
 * held, always transfer first, then categorization, both before any row is written: categorization never takes the
 * transfer lock, and no categorization pass can wait on a row this transaction holds, so the two can't deadlock.
 */
@Service
public class TransactionService {

    private final TransactionQuery query;
    private final CorrectionService corrections;
    private final TransferService transfers;
    private final CategorizationService categorization;
    private final TransferLock transferLock;
    private final CategorizationLock categorizationLock;
    private final TaxMarkService taxMarks;
    private final ReceiptSearch receiptSearch;

    public TransactionService(TransactionQuery query, CorrectionService corrections, TransferService transfers,
                              CategorizationService categorization, TransferLock transferLock,
                              CategorizationLock categorizationLock, TaxMarkService taxMarks,
                              ReceiptSearch receiptSearch) {
        this.receiptSearch = receiptSearch;
        this.query = query;
        this.corrections = corrections;
        this.transfers = transfers;
        this.categorization = categorization;
        this.transferLock = transferLock;
        this.categorizationLock = categorizationLock;
        this.taxMarks = taxMarks;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransactionPage list(TransactionFilter filter) {
        if (filter.receiptWords() == null) {
            return query.list(filter, null);
        }
        // Receipt search (docs/plans/phase-10.md §26.4): the receipt code finds and ranks the transactions; the list
        // is then those, filtered as always and in that order, each with the line of its receipt that matched.
        List<ReceiptSearch.Match> matches = receiptSearch.find(filter.receiptWords());
        Map<Long, String> lines = new HashMap<>();
        matches.forEach(match -> lines.put(match.txnId(), match.line()));
        TransactionPage page = query.list(filter, matches.stream().map(ReceiptSearch.Match::txnId).toList());
        return new TransactionPage(page.items().stream().map(t -> t.withReceiptLine(lines.get(t.id()))).toList(),
                page.page(), page.size(), page.total());
    }

    @Transactional(readOnly = true)
    public TransactionResponse get(long id) {
        return query.find(id).orElseThrow(() -> new NotFoundException("Transaction", id));
    }

    @Transactional
    public CorrectionResponse correct(long id, CorrectCategoryRequest request) {
        Correction correction = corrections.correct(id, request.categoryId(), request.appliesToMerchant());
        return CorrectionResponse.of(get(id), correction);
    }

    /** The txns without a category, grouped by merchant (docs/plans/phase-10.md §16.1). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UncategorizedMerchantsPage uncategorizedMerchants(int page, int size) {
        List<InvalidField> errors = new ArrayList<>();
        if (page < 0) {
            errors.add(new InvalidField("page", "must be 0 or more"));
        }
        if (size < 1 || size > TransactionFilter.MAX_SIZE) {
            errors.add(new InvalidField("size", "must be 1 to " + TransactionFilter.MAX_SIZE));
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return query.uncategorizedMerchants(page, size);
    }

    /** One category for every uncategorized txn of a merchant: CAT-04's correction, once per direction. */
    @Transactional
    public MerchantCategoryResponse correctMerchant(MerchantCategoryRequest request) {
        return MerchantCategoryResponse.of(corrections.correctMerchant(request.merchant(), request.categoryId()));
    }

    /** Clears a USER category; with {@code removeRule} also deletes the merchant's correction rule (full undo). */
    @Transactional
    public UndoResponse clearCorrection(long id, boolean removeRule) {
        Undo undo = removeRule ? corrections.undo(id) : corrections.clear(id);
        return UndoResponse.of(get(id), undo);
    }

    /** The user's tax mark on one txn (docs/plans/phase-10.md §18.2); the response is the txn as committed. */
    @Transactional
    public TransactionResponse markTaxDeductible(long id, TaxMarkRequest request) {
        taxMarks.mark(id, request.taxType(), request.note());
        return get(id);
    }

    @Transactional
    public TransactionResponse unmarkTaxDeductible(long id) {
        taxMarks.unmark(id);
        return get(id);
    }

    @Transactional
    public MerchantTaxMarkResponse markMerchantTaxDeductible(MerchantTaxMarkRequest request) {
        return MerchantTaxMarkResponse.of(taxMarks.markMerchant(request.merchant(), request.taxType(),
                request.note()));
    }

    @Transactional
    public MerchantTaxUnmarkResponse unmarkMerchantTaxDeductible(String merchant) {
        return MerchantTaxUnmarkResponse.of(taxMarks.unmarkMerchant(merchant));
    }

    /**
     * Marks the txn not a transfer, then runs the rules for it: a RULE or AI category of Transfer kind is cleared (a
     * USER category stays), and no Transfer-kind rule matches it again. With no other rule matching, it is listed in
     * the review queue as {@code NOT_TRANSFER_UNCATEGORIZED}.
     */
    @Transactional
    public NotTransferResponse markNotTransfer(long id) {
        transferLock.acquire();
        categorizationLock.acquire();
        NotTransferResponse marked = transfers.markNotTransfer(id);
        categorization.categorizeTxn(id);
        return marked;
    }

    /**
     * Clears "not a transfer", as before step 9d: the next detection run may link the txn, and the next rules pass or
     * AI run may categorize it. Nothing runs now, and a cleared category is not restored.
     */
    @Transactional
    public void undoNotTransfer(long id) {
        transfers.undoNotTransfer(id);
    }
}
